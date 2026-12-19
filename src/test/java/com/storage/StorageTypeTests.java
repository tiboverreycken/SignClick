package com.storage;

import be.seeseemelk.mockbukkit.MockBukkit;
import be.seeseemelk.mockbukkit.ServerMock;
import be.seeseemelk.mockbukkit.entity.PlayerMock;
import com.klanting.signclick.SignClick;
import com.klanting.signclick.configs.CommentConfig;
import com.klanting.signclick.logicLayer.companyLogic.Market;
import com.klanting.signclick.logicLayer.countryLogic.CountryManager;
import com.klanting.signclick.storageLayer.JsonProvider;
import com.klanting.signclick.storageLayer.SqlProvider;
import com.tverreycken.statefulsql.DatabaseSingleton;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.DataBaseTest;
import tools.ExpandedServerMock;
import tools.TestTools;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

public class StorageTypeTests {
    /*
    * Verify that the data is stored correctly for both values of 'storageType' in storage.yml
    * */

    private ServerMock server;
    private SignClick plugin;
    private PlayerMock testPlayer;

    @BeforeEach
    public void setUp() throws Exception {
        DataBaseTest.initDb();
        server = MockBukkit.mock(new ExpandedServerMock());
        plugin = TestTools.setupPlugin(server);
        testPlayer = TestTools.addPermsPlayer(server, plugin);
    }

    @AfterEach
    public void tearDown() throws Exception {
        MockBukkit.unmock();
        CountryManager.clear();
        Market.clear();
        DatabaseSingleton.clear();
        DataBaseTest.shutdown();
    }

    private void switchToSql(String password) throws Exception {
        CommentConfig config = SignClick.getConfigManager().getConfig("storage.yml");
        config.set("storageType", "SQL");
        config.set("sqlUrl", DataBaseTest.getConnection().getMetaData().getURL());
        config.set("sqlUser", "test");
        config.set("sqlPassword", password);
        SignClick.getConfigManager().save();

        plugin = TestTools.reboot(server);
    }

    private File getCompanyFile(){
        return new File(plugin.getDataFolder(), "companies.json");
    }

    @Test
    void jsonIsDefault(){
        assertEquals("JSON", SignClick.getConfigManager().getConfig("storage.yml").getString("storageType"));
        assertInstanceOf(JsonProvider.class, plugin.getStorage());

        assertTrue(Market.addCompany("TestCaseInc", "TCI", Market.getAccount(testPlayer)));
        plugin = TestTools.reboot(server);

        assertTrue(Market.hasBusiness("TCI"));
        assertTrue(getCompanyFile().length() > 0);
    }

    @Test
    void sqlStoresData() throws Exception {
        switchToSql("test");
        assertInstanceOf(SqlProvider.class, plugin.getStorage());
        long fileSize = getCompanyFile().length();

        assertTrue(Market.addCompany("TestCaseInc", "TCI", Market.getAccount(testPlayer)));
        assertNotNull(CountryManager.create("Belgium", testPlayer));
        Market.getCompany("TCI").addBal(1000.0);
        CountryManager.getCountry("Belgium").deposit(50);

        plugin = TestTools.reboot(server);

        assertEquals(1000.0, Market.getCompany("TCI").getBal(), 0.01);
        assertEquals(50, CountryManager.getCountry("Belgium").getBalance());

        /*
        * change data that is already in the database
        * */
        Market.getCompany("TCI").addBal(500.0);
        CountryManager.delete("Belgium", testPlayer);

        plugin = TestTools.reboot(server);

        assertEquals(1500.0, Market.getCompany("TCI").getBal(), 0.01);
        assertNull(CountryManager.getCountry("Belgium"));

        /*
        * json file not used
        * */
        assertEquals(fileSize, getCompanyFile().length());
    }

    @Test
    void switchKeepsJsonData() throws Exception {
        /*
        * data from the json files is used, when the database is still empty
        * */
        assertTrue(Market.addCompany("TestCaseInc", "TCI", Market.getAccount(testPlayer)));
        Market.getCompany("TCI").addBal(1000.0);

        switchToSql("test");
        assertEquals(1000.0, Market.getCompany("TCI").getBal(), 0.01);

        /*
        * from now on only the database is used
        * */
        Market.getCompany("TCI").addBal(1000.0);
        plugin = TestTools.reboot(server);
        assertEquals(2000.0, Market.getCompany("TCI").getBal(), 0.01);
    }

    @Test
    void reconnectAfterLostConnection() throws Exception {
        switchToSql("test");
        assertTrue(Market.addCompany("TestCaseInc", "TCI", Market.getAccount(testPlayer)));

        /*
        * close the connection from the side of the database
        * */
        DataBaseTest.getConnection().createStatement().execute(
                "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE usename = 'test' AND pid <> pg_backend_pid()");

        plugin = TestTools.reboot(server);
        assertTrue(Market.hasBusiness("TCI"));
    }

    @Test
    void wrongCredentials() throws Exception {
        /*
        * the plugin may not start with empty data, when the database is not available
        * */
        switchToSql("wrong");
        assertFalse(plugin.isEnabled());

        /*
        * the plugin saves again during tearDown, so connect correctly
        * */
        SignClick.getConfigManager().getConfig("storage.yml").set("sqlPassword", "test");
        plugin.getStorage().init(plugin);
    }

    @Test
    void sqlCreatesNoJsonFiles() throws Exception {
        /*
        * an empty companies.json would break the migrations at the next startup
        * */
        for (File file: plugin.getDataFolder().listFiles((dir, name) -> name.endsWith(".json"))){
            assertTrue(file.delete());
        }
        CommentConfig config = SignClick.getConfigManager().getConfig("storage.yml");
        config.set("storageType", "SQL");
        config.set("sqlUrl", DataBaseTest.getConnection().getMetaData().getURL());
        config.set("sqlUser", "test");
        config.set("sqlPassword", "test");
        SignClick.getConfigManager().save();
        plugin = TestTools.setupPlugin(server);

        assertEquals(0, plugin.getDataFolder().listFiles((dir, name) -> name.endsWith(".json")).length);

        plugin = TestTools.reboot(server);
        assertTrue(plugin.isEnabled());
    }
}
