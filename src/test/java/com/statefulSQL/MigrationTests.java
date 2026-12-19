package com.statefulSQL;

import be.seeseemelk.mockbukkit.MockBukkit;
import com.klanting.signclick.SignClick;
import com.klanting.signclick.migrations.Migration;
import com.tverreycken.statefulsql.ClassFlush;
import com.tverreycken.statefulsql.DatabaseSingleton;
import com.tverreycken.statefulsql.access.OrderedList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.DataBaseTest;
import tools.ExpandedServerMock;
import tools.TestTools;

import javax.tools.ToolProvider;
import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@ClassFlush
class MigrationElement {
    private int val = 7;

    public int getVal() {
        return val;
    }
}

@ClassFlush
class MigrationDummy {
    private boolean added = true;
    private int[] addedArray = {1, 2};
    private int kept = 5;
    private long retyped = 6;
    private String addedName = "name";
    private MigrationElement addedPtr = new MigrationElement();
    private List<MigrationElement> addedList = new ArrayList<>(List.of(new MigrationElement()));
    private Map<String, MigrationElement> addedMap = new HashMap<>(Map.of("A", new MigrationElement()));

    public boolean isAdded() {
        return added;
    }

    public int[] getAddedArray() {
        return addedArray;
    }

    public int getKept() {
        return kept;
    }

    public long getRetyped() {
        return retyped;
    }

    public String getAddedName() {
        return addedName;
    }

    public MigrationElement getAddedPtr() {
        return addedPtr;
    }

    public List<MigrationElement> getAddedList() {
        return addedList;
    }

    public Map<String, MigrationElement> getAddedMap() {
        return addedMap;
    }
}

public class MigrationTests {

    @TempDir
    private Path directory;

    private OrderedList<MigrationDummy> dummies;

    @BeforeEach
    public void setUp() throws Exception {
        var server = MockBukkit.mock(new ExpandedServerMock());
        TestTools.setupPlugin(server);

        DataBaseTest.initDb();
        DatabaseSingleton.clear();
        DatabaseSingleton.getInstance(DataBaseTest.getConnection());

        dummies = new OrderedList<>("a", MigrationDummy.class);
        dummies.add(new MigrationDummy());
    }

    @AfterEach
    public void tearDown() throws Exception {
        DataBaseTest.shutdown();
        DatabaseSingleton.clear();
        MockBukkit.unmock();
    }

    private void toOldSchema() throws SQLException {
        /*
        * Turn the table in how an older version of MigrationDummy would have stored it
        * */
        try (Statement stmt = DataBaseTest.getConnection().createStatement()) {
            stmt.execute("""
                    ALTER TABLE migrationdummy
                        DROP COLUMN "added", DROP COLUMN "addedArray", DROP COLUMN "addedName", DROP COLUMN "addedPtr",
                        ALTER COLUMN "retyped" TYPE INTEGER,
                        ADD COLUMN "removed" INTEGER DEFAULT 1;
                    DROP TABLE migrationdummy_list_migrationelement;
                    DROP TABLE migrationdummy_map_migrationelement;
                    """);
        }
    }

    private Path generate(){
        return DatabaseSingleton.getInstance().generateMigrationFile(directory, "2.0.6", "2.0.7-beta", Migration.TEMPLATE);
    }

    private Migration compile(Path file) throws Exception {
        int exitCode = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none",
                "-cp", System.getProperty("java.class.path"), file.toString());
        assertEquals(0, exitCode);

        /*
        * Define inside the migrations package, because the Migration constructor is package-private
        * */
        byte[] classFile = Files.readAllBytes(directory.resolve("Migrationv206v207beta.class"));
        var constructor = MethodHandles.privateLookupIn(Migration.class, MethodHandles.lookup())
                .defineClass(classFile).getDeclaredConstructor();
        constructor.setAccessible(true);
        return (Migration) constructor.newInstance();
    }

    @Test
    void noChanges() {
        assertNull(generate());
    }

    @Test
    void migrateChangedClass() throws Exception {
        toOldSchema();

        Path file = generate();
        assertEquals("Migrationv206v207beta.java", file.getFileName().toString());

        /*
        * Run twice, because another server can already have (some of) the changes
        * */
        Migration migration = compile(file);
        migration.migrate();
        migration.migrate();
        assertEquals("2.0.7-beta", SignClick.getConfigManager().getConfig("general.yml").getString("version"));
        assertNull(generate());

        /*
        * Existing row keeps its data, new fields are empty
        * */
        MigrationDummy old = dummies.get(0);
        assertEquals(5, old.getKept());
        assertEquals(6, old.getRetyped());
        assertFalse(old.isAdded());
        assertNull(old.getAddedArray());
        assertNull(old.getAddedName());
        assertNull(old.getAddedPtr());
        assertTrue(old.getAddedList().isEmpty());
        assertTrue(old.getAddedMap().isEmpty());

        /*
        * New row is stored correctly, although the column order differs from the field order
        * */
        dummies.add(new MigrationDummy());
        MigrationDummy added = dummies.get(1);
        assertEquals(5, added.getKept());
        assertEquals(6, added.getRetyped());
        assertTrue(added.isAdded());
        assertArrayEquals(new int[]{1, 2}, added.getAddedArray());
        assertEquals("name", added.getAddedName());
        assertEquals(7, added.getAddedPtr().getVal());
        assertEquals(7, added.getAddedList().get(0).getVal());
        assertEquals(7, added.getAddedMap().get("A").getVal());
    }

    @Test
    void neverOverwriteMigration() throws Exception {
        toOldSchema();
        Path file = generate();
        String content = Files.readString(file);

        assertThrows(RuntimeException.class, this::generate);
        assertEquals(content, Files.readString(file));
    }
}
