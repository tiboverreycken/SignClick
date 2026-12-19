package com.klanting.signclick.storageLayer;

import com.klanting.signclick.SignClick;
import com.klanting.signclick.configs.CommentConfig;
import com.klanting.signclick.storageLayer.entities.Entity;
import com.tverreycken.statefulsql.DatabaseSingleton;
import com.tverreycken.statefulsql.access.MapDict;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;

public class SqlProvider implements StorageProvider{
    /*
    * Store the plugin data in PostgreSQL (using StatefulSQL), instead of in json files
    * */

    private MapDict<String, SaveFile> saves;

    @Override
    public void init(JavaPlugin plugin) {
        try {
            /*
            * drivers inside a plugin jar are not detected automatically
            * */
            Class.forName("org.postgresql.Driver");
        } catch (ClassNotFoundException e) {
            throw new RuntimeException(e);
        }

        CommentConfig config = SignClick.getConfigManager().getConfig("storage.yml");

        DatabaseSingleton.clear();
        DatabaseSingleton.setConnectionDetails(config.getString("sqlUrl"),
                config.getString("sqlUser"), config.getString("sqlPassword"));

        saves = new MapDict<>("saves", String.class, SaveFile.class);
    }

    @Override
    public void shutdown() {
        try {
            DatabaseSingleton.getInstance().getConnection().close();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private void checkConnection(){
        /*
        * reconnect when the connection got lost, for example by a restart of the database
        * */
        try {
            if (!DatabaseSingleton.getInstance().getConnection().isValid(5)){
                init(SignClick.getPlugin());
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public String read(String name){
        /*
        * returns null when nothing has been saved yet
        * */
        checkConnection();

        SaveFile save = saves.get(name);
        return save == null ? null : save.getContent();
    }

    public void write(String name, String json){
        checkConnection();

        SaveFile save = saves.get(name);
        if (save == null){
            saves.createRow(name, new SaveFile(json));
        }else{
            save.setContent(json);
        }
    }

    @Override
    public <E extends Entity> boolean store(Entity entity, Class<E> type) {
        return false;
    }

    @Override
    public <T, E extends Entity> E getByKey(T key, Class<E> type) {
        return null;
    }

    @Override
    public <T, E extends Entity> E getByEntity(T entity, Class<E> type) {
        return null;
    }
}
