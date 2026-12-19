package com.klanting.signclick.migrations;

public abstract class Migration {

    /*
    * Template for DatabaseSingleton.generateMigrationFile
    * %1$s: class name, %2$s: old version, %3$s: new version, %4$s: SQL statements
    * */
    public static final String TEMPLATE = """
            package com.klanting.signclick.migrations;

            import com.klanting.signclick.SignClick;
            import com.tverreycken.statefulsql.DatabaseSingleton;

            import java.sql.SQLException;
            import java.sql.Statement;

            public class %1$s extends Migration{
                %1$s(){
                    super("%2$s", "%3$s");
                }

                @Override
                public void migrate() {
                    try (Statement stmt = DatabaseSingleton.getInstance().getConnection().createStatement()) {
                        stmt.execute(\"""
            %4$s                    \""");
                    } catch (SQLException e) {
                        throw new RuntimeException(e);
                    }

                    SignClick.getConfigManager().getConfig("general.yml").set("version", "%3$s",
                            "Latest updated version, don't change this, it will be done automatically");
                    SignClick.getConfigManager().save();
                }
            }
            """;

    private final String from;

    private final String to;

    Migration(String from, String to){
        this.from = from;
        this.to = to;
    }

    public String getFrom() {
        return from;
    }

    public String getTo() {
        return to;
    }

    public abstract void migrate();
}
