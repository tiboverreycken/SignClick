package com.klanting.signclick.utils.statefulSQL;

import com.klanting.signclick.utils.DataBase;
import com.klanting.signclick.utils.statefulSQL.access.InterceptorWrap;
import com.klanting.signclick.utils.statefulSQL.access.UuidFunction;
import com.klanting.signclick.utils.statefulSQL.defaultSerializers.*;
import com.klanting.signclick.utils.statefulSQL.internal.InternalListWrapper;
import com.klanting.signclick.utils.statefulSQL.internal.InternalMapWrapper;
import com.klanting.signclick.utils.statefulSQL.migration.MigrationManager;
import io.ebeaninternal.server.util.Str;
import net.bytebuddy.ByteBuddy;
import net.bytebuddy.description.NamedElement;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.dynamic.loading.ClassLoadingStrategy;
import net.bytebuddy.implementation.MethodDelegation;
import net.bytebuddy.matcher.ElementMatcher;
import org.apache.commons.lang3.reflect.TypeUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.gradle.internal.impldep.org.objenesis.Objenesis;
import org.gradle.internal.impldep.org.objenesis.ObjenesisStd;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.*;
import java.lang.reflect.Array;
import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;

import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.not;

record ListInsertEntry(String variable, UUID autoFlushId2, int index, String listTableName) {}
record MapInsertEntry(String variable, UUID autoFlushId2, String key, String mapTableName) {}

public class DatabaseSingleton {

    public Map<UUID, Object> getRemoveCache() {
        return removeCache;
    }

    private final Map<UUID, Object> removeCache = new HashMap<>();

    /*
    * Make sure the groupname is only used for a single class type
    * */
    private final Map<String, Class<?>> accessedMap = new HashMap<>();

    public void registerAccessedClass(String key, Class<?> clazz){

        if (accessedMap.containsKey(key) && accessedMap.get(key) != clazz){
            throw new RuntimeException("Can't access 2 different classes with same group name");
        }

        accessedMap.put(key, clazz);
    }

    private static final Set<Class<?>> manualAnnotatedClasses = new HashSet<>();

    public SerializeManager getSerializeManager() {
        return serializeManager;
    }

    private final SerializeManager serializeManager = new SerializeManager();

    public static void addClassFlush(Class<?> clazz){
        manualAnnotatedClasses.add(clazz);
    }

    public static boolean isClassFlush(Class<?> clazz){
        return clazz.isAnnotationPresent(ClassFlush.class) || manualAnnotatedClasses.contains(clazz);
    }

    private static <T> Class<?> getBuddy(Class<?> clazz, ElementMatcher.Junction<NamedElement> methods){
        /*
        * Method to construct the ByteBuddy that will intercept the defined methods
        * */
        Class<?> dynamicType = new ByteBuddy()
                .subclass(clazz)
                .implement(ByteBuddyEnhanced.class)
                .defineField("autoFlushId", UUID.class, Modifier.PUBLIC)
                .method(methods)
                .intercept(MethodDelegation.to(new InterceptorWrap<T>()))
                .make()
                .load(clazz.getClassLoader(), ClassLoadingStrategy.Default.INJECTION)
                .getLoaded();

        return dynamicType;

    }


    private final Connection connection;

    public MigrationManager getMigrationManager(){
        return new MigrationManager(connection);
    }


    // Singleton pattern
    private static DatabaseSingleton instance;

    public Connection getConnection() {
        return connection;
    }

    private DatabaseSingleton() {

        //TODO REMOVE HARDCODED CREDENTIALS
        //DISCLAIMER: NOT UNSAFE BECAUSE ARE DUMMY CREDENTIALS
        String URL = "jdbc:postgresql://localhost:5432/signclick";
        String USER = "postgres";
        String PASSWORD = "postgres";

        DataBase db = new DataBase(URL, USER, PASSWORD);
        this.connection = db.getConnection();
    }

    private DatabaseSingleton(Connection connection) {
        this.connection = connection;
    }

    public static DatabaseSingleton getInstance() {
        if (instance == null) {
            instance = new DatabaseSingleton();
        }
        return instance;
    }

    public static DatabaseSingleton getInstance(Connection connection) {
        if (instance == null) {
            instance = new DatabaseSingleton(connection);
        }
        return instance;
    }

    private static String mapJavaTypeToSQL(Class<?> type) {
        if (type == int.class || type == Integer.class) return "int4";
        if (type == long.class || type == Long.class) return "int8";
        if (type == short.class || type == Short.class) return "int2";
        if (type == byte.class || type == Byte.class) return "int2";
        if (type == boolean.class || type == Boolean.class) return "bool";
        if (type == float.class || type == Float.class) return "float4";
        if (type == double.class || type == Double.class) return "float8";
        if (type == char.class || type == Character.class) return "bpchar";
        if (type == String.class) return "varchar";

        return null;
    }

    public <T> T wrap(Class<?> clazz, @NotNull Map<String, Object> values){
        return wrap(clazz, values, false);
    }

    public Class<?> getRealClass(UUID autoFlushId){
        /*
         * get real class type
         * */
        String sql = "SELECT * FROM statefulSQLLookupTable WHERE autoFlushID = ?";
        try {
            PreparedStatement stmt = DatabaseSingleton.getInstance().getConnection().prepareStatement(sql);
            stmt.setObject(1, autoFlushId);
            ResultSet rs = stmt.executeQuery();
            boolean suc6 = rs.next();
            assert suc6;
            String className = rs.getString("className");

            if (className.equals("NULL")){
                return null;
            }

            return Class.forName(className);
        }catch (SQLException e){
            throw new RuntimeException(e);
        } catch (ClassNotFoundException e) {
            throw new RuntimeException(e);
        }

    }

    public <T> T wrap(Class<?> clazz, @NotNull Map<String, Object> values, boolean ptr){
        /**
        * gets class and list of values, and initialize object with its values and autoFlushId
        * */
        assert !(ByteBuddyEnhanced.class.isAssignableFrom(clazz));

        /*
        * initialize object without constructor
        * */
        Objenesis objenesis = new ObjenesisStd();

        /*
        * override base object with bytebuddy
        * this doesn't intercept, but embeds autoFlushId as field to instance
        * */

        Class<?> dynamicType;
        if (ptr){
            /*
            * forwards all to interceptor
            * */
            dynamicType = getBuddy(clazz, not(named("clone")));
        }else{
            dynamicType = getBuddy(clazz, named("equals"));
        }

        assert (ByteBuddyEnhanced.class.isAssignableFrom(dynamicType));

        T instance = (T) objenesis.newInstance(dynamicType);

        /*
        * Set each field manually
        * */
        if (values == null){
            return null;
        }

        for (var entry : values.entrySet()) {

            if (entry.getKey().equals("autoflushid")){
                try {
                    var field = dynamicType.getDeclaredField("autoFlushId");
                    field.setAccessible(true);
                    field.set(instance, entry.getValue());
                }catch (Exception e){
                    throw new RuntimeException("AutoFlushId is not a valid field");
                }

                continue;
            }

            try {
                /*
                * get target field from base clazz
                * */
                Field field = getADeclaredField(clazz, entry.getKey());

                Class<?> type = field.getType();

                /*
                * When ptr to other class
                * */

                if (isClassFlush(type) && entry.getValue() != null){
                    Class<?> dynamicType2 = getBuddy(type, not(named("clone")));

                    Object obj  = objenesis.newInstance(dynamicType2);
                    dynamicType2.getField("autoFlushId").set(obj, entry.getValue());

                    field.setAccessible(true);
                    field.set(instance, obj);

                    continue;
                }

                /*
                * skip when attribute static
                * */
                if (Modifier.isStatic(field.getModifiers())){
                    continue;
                }

                /*
                * map field
                * */
                field.setAccessible(true);
                if(mapJavaTypeToSQL(type) != null) {
                    field.set(instance, entry.getValue());
                }else if(type == List.class || type == Map.class){
                    field.set(instance, entry.getValue());
                }else if (entry.getValue() != null && entry.getValue().getClass() == String.class){
                    field.set(instance, serializeManager.deserialize(type, (String) entry.getValue()));
                }else{

                    Object value = entry.getValue();
                    if (field.getType().isArray()){
                        /*
                        * in case of null array, kind of array typecast
                        * */
                        int length = Array.getLength(value);

                        Object copy = Array.newInstance(field.getType().getComponentType(), length);
                        for (int i = 0; i < length; i++) {
                            Object element = Array.get(value, i);
                            Array.set(copy, i, element);
                        }
                        value = copy;

                    }

                    field.set(instance, value);
                }

            } catch (NoSuchFieldException e) {
                e.printStackTrace();
                throw new RuntimeException(e);
            } catch (IllegalAccessException e) {
                e.printStackTrace();
                throw new RuntimeException(e);
            }
        }

        assert instance instanceof ByteBuddyEnhanced;

        return instance;
    }

    public <T> List<T> getAll(String groupName, String accessMethodType, Class<T> clazz) {
        /**
        * get all elements for a given, groupName, accessMethodType and Clazz
        * Clazz: plain class
        * */
        assert !(ByteBuddyEnhanced.class.isAssignableFrom(clazz));

        String tableName = getTableName(clazz);
        String sql = "SELECT t.* FROM " + tableName+ " t JOIN statefulSQL" + accessMethodType +" o ON t.autoflushid = o.autoflushid JOIN statefulSQL s ON o.id = s.id WHERE s.groupname = ?";

        List<T> entities = new ArrayList<>();

        try {
            PreparedStatement stmt = connection.prepareStatement(sql);
            stmt.setString(1, groupName);

            ResultSet rs = stmt.executeQuery();

            /*
            * Go over each loaded row
            * */
            while (rs.next()) {
                Map<String, Object> row = new HashMap<>();

                ResultSetMetaData meta = rs.getMetaData();
                int columnCount = meta.getColumnCount();

                for (int i = 1; i <= columnCount; i++) {
                    String columnName = meta.getColumnLabel(i);
                    Object value = rs.getObject(i);
                    row.put(columnName, value);
                }

                T instance = wrap(clazz, row);
                entities.add(instance);
            }

        } catch (SQLException e) {
            e.printStackTrace();
        }

        for (T entity: entities){
            assert entity instanceof ByteBuddyEnhanced;
        }

        return entities;
    }

    public <T> T getObjectByKey(UUID key, Class<?> clazz){
        return getObjectByKey(key, clazz, false);
    }

    public <T> T getObjectByKey(UUID key, Class<?> clazz, boolean ptr){
        if (clazz == null){
            return null;
        }

        assert !(ByteBuddyEnhanced.class.isAssignableFrom(clazz));

        Map<String, Object> values = DatabaseSingleton.getInstance().getDataByKey(key, clazz);
        T instance = DatabaseSingleton.getInstance().wrap(clazz, values, ptr);

        if (instance == null){
            return null;
        }

        assert instance instanceof ByteBuddyEnhanced;

        return instance;
    }

    public static String getTableName(Class<?> clazz){
        return clazz.getSimpleName().toLowerCase();
    }

    private Map<String, Object> getDataByKey(UUID key, Class<?> clazz){
        /*
        * when item null, return null
        * */
        String sql = "SELECT isBull FROM statefulSQLLookupTable WHERE autoFlushID = ?";
        try {
            PreparedStatement stmt = DatabaseSingleton.getInstance().getConnection().prepareStatement(sql);
            stmt.setObject(1, key);
            ResultSet rs = stmt.executeQuery();
            boolean suc6 = rs.next();
            assert suc6;
            boolean isNull = rs.getBoolean("isBull");
            if (isNull){
                return null;
            }
        } catch (SQLException e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }


        /*
        * Provide autoFlushId and get the corresponding values
        * Clazz: plain class
        * */
        assert !(ByteBuddyEnhanced.class.isAssignableFrom(clazz));

        String tableName = getTableName(clazz);
        sql = "SELECT * FROM " + tableName + " WHERE autoFlushId = ?::uuid";

        try {
            PreparedStatement stmt = connection.prepareStatement(sql);
            stmt.setObject(1, key);

            ResultSet rs = stmt.executeQuery();

            if (rs.next()) {

                Map<String, Object> row = new HashMap<>();

                ResultSetMetaData meta = rs.getMetaData();
                /*
                * load simple attributes
                * */
                int columnCount = meta.getColumnCount();
                for (int i = 1; i <= columnCount; i++) {
                    String columnName = meta.getColumnLabel(i);
                    Object value = rs.getObject(i);

                    if (columnName.equalsIgnoreCase("autoflushid")){
                        row.put(columnName, value);
                        continue;
                    }

                    Field field = getADeclaredField(clazz, columnName);
                    if (value != null && value.getClass() == String.class && field.getType() != String.class){
                        row.put(columnName, serializeManager.deserialize(field.getType(), (String) value));
                    }else{
                        row.put(columnName, value);
                    }
                }

                /*
                * load internal lists
                * */
                for(Field field: getAllDeclaredFields(clazz)){
                    if(field.getType() != List.class && !field.getType().isArray()){
                        continue;
                    }

                    Type fieldType = field.getGenericType();

                    boolean wasArray = false;
                    if (field.getType().isArray()){
                        fieldType = TypeUtils.parameterize(List.class, field.getType().getComponentType());
                        wasArray = true;
                    }

                    if (!(fieldType instanceof ParameterizedType parameterizedType)) {
                        continue;
                    }
                    Type[] typeArgs = parameterizedType.getActualTypeArguments();
                    Type elementType = typeArgs[0];
                    if (!(elementType instanceof Class<?> clazz2)) {
                        continue;
                    }
                    if(!isClassFlush(clazz2)){
                        continue;
                    }
                    String listTableName = getTableName(clazz)+"_list_"+getTableName(clazz2);
                    String name = field.getName();

                    List<Object> internalList = new InternalListWrapper<>(listTableName, key, clazz2, name);

                    if (wasArray){
                       row.put(name, internalList.toArray());
                    }else{
                        row.put(name, internalList);
                    }


                }

                /*
                * load internal maps
                * */
                for(Field field: getAllDeclaredFields(clazz)){
                    if(field.getType() != Map.class){
                        continue;
                    }

                    if (!(field.getGenericType() instanceof ParameterizedType parameterizedType)) {
                        continue;
                    }
                    Type[] typeArgs = parameterizedType.getActualTypeArguments();
                    Type keyType = typeArgs[0];
                    Type elementType = typeArgs[1];
                    if (!(elementType instanceof Class<?> clazz2)) {
                        continue;
                    }
                    if (!(keyType instanceof Class<?> keyClazz)) {
                        continue;
                    }

                    if(!isClassFlush(clazz2)){
                        continue;
                    }
                    String mapTableName = getTableName(clazz)+"_map_"+getTableName(clazz2);
                    String name = field.getName();

                    InternalMapWrapper<Object, Object> internalList = new InternalMapWrapper<>(mapTableName, key, keyClazz, clazz2, name);
                    row.put(name, internalList);

                }


                return row;
            }

        } catch (SQLException e) {
            e.printStackTrace();
        } catch (NoSuchFieldException e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }

        return new HashMap<>();
    }

    public UUID getIdByGroup(String groupName, String type){
        String sql = "SELECT * FROM statefulSQL WHERE groupName = ? AND type = ?";

        try {
            PreparedStatement stmt = connection.prepareStatement(sql);
            stmt.setObject(1, groupName);
            stmt.setObject(2, type);

            ResultSet rs = stmt.executeQuery();

            if (rs.next()) {
                return (UUID) rs.getObject(1);
            }



        } catch (SQLException e) {
            e.printStackTrace();
        }
        return null;

    }

    public boolean tableExists(String tableName){

        try {
            DatabaseMetaData meta = connection.getMetaData();

            ResultSet rs = meta.getTables(
                    null,          // catalog
                    "public",      // schema (case-sensitive in some DBs)
                    tableName.toLowerCase(),       // table name
                    new String[]{"TABLE"});

            boolean exists = rs.next();
            return exists;
        }catch (Exception e){
            e.printStackTrace();
        }
        return false;
    }

    public void checkSetupTable(String name, String type){

        if(!tableExists("statefulSQLLookupTable")){
            String tableCreation = String.format("""
                        CREATE TABLE %s (
                        autoFlushId UUID PRIMARY KEY DEFERRABLE INITIALLY DEFERRED,
                        className VARCHAR NOT NULL,
                        isBull BOOLEAN DEFAULT FALSE,
                        referenceCount BIGINT DEFAULT 1
                        );
                        """, "statefulSQLLookupTable");
            /*
            * isNull not allowed because conflict with SQL syntax, but is basically a null flag
            * */
            try {
                PreparedStatement stmt = connection.prepareStatement(tableCreation);

                stmt.executeUpdate();

            } catch (SQLException e) {
                e.printStackTrace();
            }

        }

        if (!tableExists("statefulSQL")){
            String tableCreation = String.format("""
                        CREATE TABLE %s (
                        id UUID PRIMARY KEY DEFERRABLE INITIALLY DEFERRED DEFAULT gen_random_uuid() ,
                        type VARCHAR NOT NULL,
                        groupName VARCHAR NOT NULL
                        );
                        """, "statefulSQL");

            try {
                PreparedStatement stmt = connection.prepareStatement(tableCreation);

                stmt.executeUpdate();

            } catch (SQLException e) {
                e.printStackTrace();
            }

        }

        if (!tableExists("statefulSQLOrderedList")){
            String tableCreation = String.format("""
                        CREATE TABLE %s (
                        id UUID NOT NULL,
                        index INT NOT NULL,
                        autoFlushId UUID NOT NULL,
                        PRIMARY KEY(id, index) DEFERRABLE INITIALLY DEFERRED
                        );
                        """, "statefulSQLOrderedList");

            try {
                PreparedStatement stmt = connection.prepareStatement(tableCreation);

                stmt.executeUpdate();

            } catch (SQLException e) {
                e.printStackTrace();
            }

        }

        if (!tableExists("statefulSQLMapDict")){
            /*
            * key can be UUID (of real key), INT or STRING (but always serialize to string)
            * */
            String tableCreation = String.format("""
                        CREATE TABLE %s (
                        id UUID NOT NULL,
                        key VARCHAR NOT NULL,
                        autoFlushId UUID NOT NULL,
                        PRIMARY KEY(id, key) DEFERRABLE INITIALLY DEFERRED
                        );
                        """, "statefulSQLMapDict");

            try {
                PreparedStatement stmt = connection.prepareStatement(tableCreation);

                stmt.executeUpdate();

            } catch (SQLException e) {
                e.printStackTrace();
            }

        }


        String sql = "SELECT * FROM statefulSQL WHERE groupName = ? AND type = ?";

        try {
            PreparedStatement stmt = connection.prepareStatement(sql);
            stmt.setObject(1, name);
            stmt.setObject(2, type);

            ResultSet rs = stmt.executeQuery();

            if (!rs.next()) {
                String insertSql = "INSERT INTO statefulSQL (type, groupName) VALUES (?, ?) RETURNING id";
                PreparedStatement insertStmt = connection.prepareStatement(insertSql);
                insertStmt.setString(1, type);
                insertStmt.setString(2, name);
                ResultSet rs2 = insertStmt.executeQuery();

                rs2.next();
                UUID id = (UUID) rs2.getObject(1);
            }



        } catch (SQLException e) {
            e.printStackTrace();
        }


    }

    private boolean checkListAttributeTable(Class<?> parent, Field field, List<Class<?>> blackList){

        Type fieldType = field.getGenericType();

        if (field.getType().isArray()){
            fieldType = TypeUtils.parameterize(List.class, field.getType().getComponentType());
        }

        if (!(fieldType instanceof ParameterizedType parameterizedType)) {
            return false;
        }

        Type[] typeArgs = parameterizedType.getActualTypeArguments();

        Type elementType = typeArgs[0];
        if (!(elementType instanceof Class<?> clazz2)) {
            return false;
        }

        if (!blackList.contains(clazz2) && isClassFlush(clazz2)){
            checkTable(clazz2, blackList);
        }

        if(!isClassFlush(clazz2)){
            /*
            * This case, we will serialize entire list
            * */
            return false;
        }

        String tableCreation = String.format("""
                        CREATE TABLE %s (
                        variable VARCHAR NOT NULL,
                        autoFlushId1 UUID NOT NULL,
                        autoFlushId2 UUID NOT NULL,
                        index INT NOT NULL,
                        
                        PRIMARY KEY (variable, autoFlushId1, index) DEFERRABLE INITIALLY DEFERRED
                        );
                        """, getTableName(parent)+"_list_"+getTableName(clazz2));
        //TODO add foreign keys, but only after main table creation, so alter TABLE, with recursion, when main loop is done only (to later)

        try {
            PreparedStatement stmt = connection.prepareStatement(tableCreation);

            stmt.executeUpdate();

        } catch (SQLException e) {
            e.printStackTrace();
        }
        return true;

    }

    private boolean checkMapAttributeTable(Class<?> parent, Field field, List<Class<?>> blackList){

        if (!(field.getGenericType() instanceof ParameterizedType parameterizedType)) {
            return false;
        }

        Type[] typeArgs = parameterizedType.getActualTypeArguments();

        Type keyType = typeArgs[0];
        Type elementType = typeArgs[1];
        if (!(elementType instanceof Class<?> clazz2)) {
            return false;
        }

        if (!blackList.contains(clazz2) && isClassFlush(clazz2)){
            checkTable(clazz2, blackList);
        }

        if(!isClassFlush(clazz2)){
            /*
             * This case, we will serialize entire list
             * */
            return false;
        }

        String tableCreation = String.format("""
                        CREATE TABLE %s (
                        variable VARCHAR NOT NULL,
                        autoFlushId1 UUID NOT NULL,
                        autoFlushId2 UUID NOT NULL,
                        key VARCHAR NOT NULL,
                        
                        PRIMARY KEY (variable, autoFlushId1, key) DEFERRABLE INITIALLY DEFERRED
                        );
                        """, getTableName(parent)+"_map_"+getTableName(clazz2));
        //TODO add foreign keys, but only after main table creation, so alter TABLE, with recursion, when main loop is done only (to later)

        try {
            PreparedStatement stmt = connection.prepareStatement(tableCreation);

            stmt.executeUpdate();

        } catch (SQLException e) {
            e.printStackTrace();
        }
        return true;

    }

    private String fieldToColumn(Field field, List<Class<?>> blackList){
        assert field != null;
        assert blackList != null;

        /**
        * Convert a Field to its corresponding column representation,
        * When no valid direct conversion exists, raise error
        * */
        Class<?> type = field.getType();
        String columnName = field.getName();
        String sqlType = mapJavaTypeToSQL(type);

        if (sqlType != null) { // only primitives
            return "\""+columnName+"\"" + " " + sqlType;
        }
        if (isClassFlush(type)){
            if (!blackList.contains(type)){
                checkTable(type, blackList);
            }
            return "\""+columnName+"\""+ " UUID";

        }

        if (serializeManager.hasSerializer(type)){
            return "\""+columnName+"\""+ " VARCHAR";
        }

        throw new RuntimeException("Unsupported FIELD "+type);
    }

    public List<String> getTableColumns(Class<?> clazz, List<Class<?>> blackList){
        /**
         * helper function to create table in checkTable
         * */

        List<String> columns = new ArrayList<>();
        List<String> foreignKeys = new ArrayList<>();
        List<Field> fields = getAllDeclaredFields(clazz); // all fields declared in the class
        for (Field field : fields) {
            Class<?> type = field.getType();
            String columnName = field.getName();

            //Convert list to additional relation entity
            if (type == List.class || type.isArray()){
                boolean other = checkListAttributeTable(clazz, field, blackList);

                /*
                 * keep going when List needs to be serialized (when not pointing to other serializable objects)
                 * */
                if (other){
                    continue;
                }
            }

            if (type == Map.class){
                //TODO see ARRAYS AS LIST HERE
                boolean other = checkMapAttributeTable(clazz, field, blackList);

                /*
                 * keep going when Map needs to be serialized (when not pointing to other serializable objects)
                 * */
                if (other){
                    continue;
                }
            }
            if (columnName.startsWith("$")){
                continue;
            }

            columns.add(fieldToColumn(field, blackList));


        }
        columns.addAll(foreignKeys);

        return columns;
    }

    public void checkTable(Class<?> clazz, List<Class<?>> blackList){
        /**
         * Check if the SQL table for the given class already exists
         * */
        assert clazz != null;
        assert blackList != null;
        assert clazz.isArray() || mapJavaTypeToSQL(clazz) == null: "Cannot Serialize Primitive";

        blackList.add(clazz);

        if (tableExists(getTableName(clazz))){
            return;
        }

        List<String> columns = getTableColumns(clazz, blackList);

        String columnDefs = String.join(",\n    ", columns);
        String tableName = getTableName(clazz);

        String comma = (columnDefs.length() > 0) ? ",":"";
        String tableCreation = String.format("""
                CREATE TABLE %s (
                autoFlushId UUID PRIMARY KEY DEFAULT gen_random_uuid()"""+comma+"""
                    %s
                );
                """, tableName, columnDefs);

        try {
            PreparedStatement stmt = connection.prepareStatement(tableCreation);
            stmt.executeUpdate();

        } catch (SQLException e) {
            e.printStackTrace();
        }

    }

    public static List<Field> getAllDeclaredFields(Class<?> clazz) {
        List<Field> fields = new ArrayList<>();

        while (clazz != null && clazz != Object.class && isClassFlush(clazz)) {
            fields.addAll(Arrays.asList(clazz.getDeclaredFields()));
            clazz = clazz.getSuperclass();
        }

        return fields;
    }

    public static Field getADeclaredField(Class<?> clazz, String fieldName) throws NoSuchFieldException {

        while (clazz != null && clazz != Object.class) {
            try{
                Field field = clazz.getDeclaredField(fieldName);
                return field;
            }catch (NoSuchFieldException e){
                clazz = clazz.getSuperclass();
            }

        }
        throw new NoSuchFieldException("NO field "+fieldName);
    }

    public static Class<?> getOriginalClass(Class<?> clazz){
        while (ByteBuddyEnhanced.class.isAssignableFrom(clazz)){
            clazz = clazz.getSuperclass();
        }
        return clazz;
    }

    public <T> UUID store(T entity, UuidFunction storeTableFunc) {
        return store(entity, storeTableFunc, true);
    }


    public <T> UUID store(T entity, UuidFunction storeTableFunc, boolean storeInTable) {
        return store(entity, storeTableFunc, storeInTable, new HashMap<>());
    }

    private List<Object> arrayToList(Object value){
        List<Object> list = new ArrayList<>();

        int length = Array.getLength(value);
        for (int i = 0; i < length; i++) {
            list.add(Array.get(value, i));
        }
        return list;
    }

    private void IncreaseReferenceCount(UUID autoFlushId){
        System.out.println("INCR "+autoFlushId);
        /*
         * update reference count 'referenceCount'
         * */
        String updateSql =
                "UPDATE statefulSQLLookupTable" +
                        " SET referenceCount = referenceCount + 1 " +
                        " WHERE autoFlushId = ?";

        try{
            PreparedStatement insertStmt = connection.prepareStatement(updateSql);
            insertStmt.setObject(1, autoFlushId);
            insertStmt.executeUpdate();
        }catch (SQLException e){

        }
    }

    private void DecreaseReferenceCount(UUID autoFlushId){
        System.out.println("INCR "+autoFlushId);
        /*
         * update reference count 'referenceCount'
         * */
        String updateSql =
                "UPDATE statefulSQLLookupTable" +
                        " SET referenceCount = referenceCount - 1 " +
                        " WHERE autoFlushId = ?";

        try{
            PreparedStatement insertStmt = connection.prepareStatement(updateSql);
            insertStmt.setObject(1, autoFlushId);
            insertStmt.executeUpdate();
        }catch (SQLException e){

        }
    }

    public <T> UUID store(T entity, UuidFunction storeTableFunc, boolean storeInTable, Map<Object, UUID> discoveredMap) {

        assert tableExists("statefulSQLLookupTable");

        if (entity == null){
            UUID autoFlushId = UUID.randomUUID();

            /*
             * add class to lookup table
             * */
            try {
                String insertSql = "INSERT INTO statefulSQLLookupTable (className, autoFlushId, isBull) VALUES (?, ?, true)";
                PreparedStatement insertStmt = connection.prepareStatement(insertSql);

                insertStmt.setObject(1, "NULL");
                insertStmt.setObject(2, autoFlushId);
                insertStmt.executeUpdate();

                if (storeInTable){
                    storeTableFunc.apply(autoFlushId);
                }

            }catch (Exception e){
                e.printStackTrace();
                throw new RuntimeException("FAILED TO ADD null");
            }

            return autoFlushId;
        }

        if (discoveredMap.containsKey(entity)){
            return discoveredMap.get(entity);
        }

        /*
        * In case when we are linking an object already stored in the SQL backend.
        * */
        Class<T> originalClazz = (Class<T>) entity.getClass();
        Class<T> clazz = (Class<T>) getOriginalClass(entity.getClass());

        UUID autoFlushId;

        if (ByteBuddyEnhanced.class.isAssignableFrom(originalClazz)){
            /*
            * Case when object already has autoFlushId
            * */

            try{
                autoFlushId = (UUID) originalClazz.getDeclaredField("autoFlushId").get(entity);
            }catch (Exception e){
                throw new RuntimeException(e);
            }

            /*
            * when removed (in remove cache, store again)
            * */
            if (!removeCache.containsKey(autoFlushId)){
                IncreaseReferenceCount(autoFlushId);

                return autoFlushId;
            }
            entity = (T) removeCache.get(autoFlushId);
            /*
            * set the clazz to main clazz, not the byteBuddy with autoFlushId
            * New creation creates object again with original UUID, so cache not needed anymore
            * */
            removeCache.remove(autoFlushId);

            clazz = (Class<T>) originalClazz.getSuperclass();
        }else{
            autoFlushId = UUID.randomUUID();
        }

        assert !(ByteBuddyEnhanced.class.isAssignableFrom(clazz));
        assert clazz.isArray() || mapJavaTypeToSQL(clazz) == null: "Cannot Serialize a Primitive";
        /*
        * Start storing a completely new object
        * */

        try {

            DatabaseMetaData metaData = connection.getMetaData();

            List<String> columns = new ArrayList<>();
            ResultSet rs = metaData.getColumns(null, "public", getTableName(clazz), null);

            boolean tableExists = rs.next();
            if (!tableExists){
                checkTable(clazz, new ArrayList<>());
                rs = metaData.getColumns(null, "public", getTableName(clazz), null);
                tableExists = rs.next();
            }

            while (tableExists) {
                String columnName = rs.getString("COLUMN_NAME");

                if (columnName.equalsIgnoreCase("autoFlushId")){
                    tableExists = rs.next();
                    continue;
                }

                columns.add("\""+columnName+"\"");

                tableExists = rs.next();
            }

            //TODO recursively store all storable to which we have a ptr.

            List<ListInsertEntry> listInsertEntries = new ArrayList<>();
            List<MapInsertEntry> mapInsertEntries = new ArrayList<>();

            List<Pair<String, Object>> values = new ArrayList<>();

            /*
            * need precomputed id, in case of import cycles
            * */
            discoveredMap.put(entity, autoFlushId);

            for (Field field: getAllDeclaredFields(clazz)){
                field.setAccessible(true);

                Class<?> type2 = getOriginalClass(field.getType());

                Object data = field.get(entity);
                if (data != null){
                    type2 = getOriginalClass(data.getClass());
                }

                /*
                * special java things such as $assertion
                * */
                if (field.getName().startsWith("$")){
                    continue;
                }

                if (isClassFlush(type2) && data != null){
                    UUID uuid = store(data, storeTableFunc, false, discoveredMap);
                    values.add(Pair.of(field.getName(), uuid));
                    continue;
                }

                if (mapJavaTypeToSQL(type2) != null) {
                    values.add(Pair.of(field.getName(), data));
                }else if (List.class.isAssignableFrom(type2) || type2.isArray()){

                    Type fieldType = field.getGenericType();

                    boolean wasArray = false;
                    if (type2.isArray()){
                        data = arrayToList(data);
                        fieldType = TypeUtils.parameterize(List.class, type2.getComponentType());
                        type2 = List.class;
                        wasArray = true;
                    }

                    if (!(fieldType instanceof ParameterizedType parameterizedType)) {
                        values.add(Pair.of(field.getName(), serializeManager.serialize(type2, data)));
                        continue;
                    }
                    Type[] typeArgs = parameterizedType.getActualTypeArguments();
                    Type elementType = typeArgs[0];
                    if (!(elementType instanceof Class<?> clazz2)) {
                        values.add(Pair.of(field.getName(), serializeManager.serialize(type2, data)));
                        continue;
                    }
                    if(!isClassFlush(clazz2)){
                        values.add(Pair.of(field.getName(), serializeManager.serialize(type2, data)));
                        continue;
                    }
                    String listTableName = getTableName(clazz)+"_list_"+getTableName(clazz2);
                    String variable = field.getName();

                    int index = 0;

                    List<Object> objAsList;
                    if (wasArray){
                        objAsList = new ArrayList<>();
                        int length = Array.getLength(field.get(entity));
                        for (int i = 0; i < length; i++) {
                            Object element = Array.get(field.get(entity), i);
                            objAsList.add(element);
                        }
                    }else{
                        objAsList = (List<Object>) field.get(entity);
                    }


                    for (Object targetObj: objAsList){
                        UUID autoFlushId2 = store(targetObj, storeTableFunc, false, discoveredMap);

                        listInsertEntries.add(new ListInsertEntry(variable, autoFlushId2, index, listTableName));
                        index += 1;
                    }
                }else if (Map.class.isAssignableFrom(type2)){
                    if (!(field.getGenericType() instanceof ParameterizedType parameterizedType)) {
                        values.add(Pair.of(field.getName(), serializeManager.serialize(type2, data)));
                        continue;
                    }

                    Type[] typeArgs = parameterizedType.getActualTypeArguments();

                    Type keyType = typeArgs[0];
                    Type elementType = typeArgs[1];
                    if (!(elementType instanceof Class<?> clazz2)) {
                        values.add(Pair.of(field.getName(), serializeManager.serialize(type2, data)));
                        continue;
                    }

                    if(!isClassFlush(clazz2)){
                        values.add(Pair.of(field.getName(), serializeManager.serialize(type2, data)));
                        continue;
                    }
                    String mapTableName = getTableName(clazz)+"_map_"+getTableName(clazz2);
                    String variable = field.getName();

                    for (Map.Entry<Object, Object> entry: ((Map<Object, Object>) field.get(entity)).entrySet()){

                        Object key = entry.getKey();
                        Object targetObj = entry.getValue();

                        UUID autoFlushId2 = store(targetObj, storeTableFunc, false, discoveredMap);

                        mapInsertEntries.add(new MapInsertEntry(variable, autoFlushId2, key.toString(), mapTableName));
                    }

                }else{
                    values.add(Pair.of(field.getName(), serializeManager.serialize(type2, data)));
                }

            }

            String colNames = String.join(", ", columns);
            String placeholders = columns.stream().map(c -> "?").collect(Collectors.joining(", "));

            String insertSql = "INSERT INTO "+getTableName(clazz)+" (" + colNames + ", autoFlushId) VALUES (" + placeholders + ", ?)";
            PreparedStatement insertStmt = connection.prepareStatement(insertSql);

            for (int i = 0; i < values.size(); i++) {
                assert colNames.contains(values.get(i).getLeft());
                insertStmt.setObject(i + 1, values.get(i).getRight()); // JDBC is 1-indexed
            }
            insertStmt.setObject(values.size()+1, autoFlushId);
            insertStmt.executeUpdate();

            /*
            * add class to lookup table
            * */
            insertSql = "INSERT INTO statefulSQLLookupTable (className, autoFlushId) VALUES (?, ?)";
            insertStmt = connection.prepareStatement(insertSql);

            insertStmt.setObject(1, getOriginalClass(entity.getClass()).getName());
            insertStmt.setObject(2, autoFlushId);
            insertStmt.executeUpdate();


            if (storeInTable){
                storeTableFunc.apply(autoFlushId);
            }

            /*
            * make the internal list connections
            * */
            for (ListInsertEntry lie: listInsertEntries){
                String listTableName = lie.listTableName();
                String insertListSql = "INSERT INTO "+listTableName+" (variable, autoFlushId1, autoFlushId2, index) VALUES (?, ?, ?, ?)";

                insertStmt = DatabaseSingleton.getInstance().getConnection().prepareStatement(insertListSql);
                insertStmt.setString(1, lie.variable());
                insertStmt.setObject(2, autoFlushId);
                insertStmt.setObject(3, lie.autoFlushId2());
                insertStmt.setObject(4, lie.index());
                insertStmt.executeUpdate();
            }

            /*
             * make the internal map connections
             * */
            for (MapInsertEntry lie: mapInsertEntries){
                String mapTableName = lie.mapTableName();
                String insertListSql = "INSERT INTO "+mapTableName+" (variable, autoFlushId1, autoFlushId2, key) VALUES (?, ?, ?, ?)";

                insertStmt = DatabaseSingleton.getInstance().getConnection().prepareStatement(insertListSql);
                insertStmt.setString(1, lie.variable());
                insertStmt.setObject(2, autoFlushId);
                insertStmt.setObject(3, lie.autoFlushId2());
                insertStmt.setString(4, lie.key());
                insertStmt.executeUpdate();
            }

            return autoFlushId;


        }catch (SQLException e){
            e.printStackTrace();
            throw new RuntimeException(e);
        } catch (IllegalAccessException e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }

    }

    private boolean checkHasEntries(UUID key) throws SQLException {
        /*
        * quick method to check validity, by verifying no entries are in top level data structs of the given key
        * */

        /*
         * Check no orderedList references anymore
         * */
        String sql = "SELECT COUNT(*) FROM statefulSQL"+"OrderedList"+" WHERE autoflushid = ?";

        PreparedStatement ps = connection.prepareStatement(sql);
        ps.setObject(1, key);
        ResultSet rs = ps.executeQuery();
        rs.next();
        int countOrderedList = rs.getInt(1);

        /*
         * Check no mapDict references anymore
         * */
        sql = "SELECT COUNT(*) FROM statefulSQL"+"MapDict"+" WHERE autoflushid = ?";

        ps = connection.prepareStatement(sql);
        ps.setObject(1, key);
        rs = ps.executeQuery();
        rs.next();
        int countMapDict = rs.getInt(1);

        return countOrderedList != 0 || countMapDict != 0;
    }

    public <T> void checkDelete(UUID key, Class<?> clazz){
        try {


            /*
             * Check if internal nodes have references
             * */
            String sql = "SELECT referenceCount FROM statefulSQLLookupTable WHERE autoflushid = ?";

            PreparedStatement ps = connection.prepareStatement(sql);
            ps.setObject(1, key);
            ResultSet rs = ps.executeQuery();
            rs.next();
            int referenceCount = rs.getInt(1);

            if (referenceCount > 1){
                DecreaseReferenceCount(key);
                return;
            }

            assert !checkHasEntries(key);

            /*
            * store object in remove cache, in case temp ptr stills stored
            * */
            Object removedObject = getObjectByKey(key, clazz);
            removeCache.put(key, removedObject);

            /*
            * Delete from table
            * */
            String tableName = getTableName(clazz);

            sql = "DELETE FROM "+tableName+" WHERE autoflushid = ?";

            ps = DatabaseSingleton.getInstance().getConnection().prepareStatement(sql);
            ps.setObject(1, key);
            ps.executeUpdate();

            /*
            * delete from lookup table
            * */
            tableName = "statefulsqllookuptable";

            sql = "DELETE FROM "+tableName+" WHERE autoflushid = ?";

            ps = DatabaseSingleton.getInstance().getConnection().prepareStatement(sql);
            ps.setObject(1, key);
            ps.executeUpdate();

        }catch (Exception e){
            e.printStackTrace();
        }
    }

    public <T> void update(UUID key, T entity) {
        try {
            Class<T> clazz = (Class<T>) entity.getClass().getSuperclass();

            DatabaseMetaData metaData = connection.getMetaData();

            List<String> columns = new ArrayList<>();
            ResultSet rs = metaData.getColumns(null, "public", getTableName(clazz), null);

            boolean tableExists = rs.next();
            if (!tableExists){
                checkTable(clazz, new ArrayList<>());
                rs = metaData.getColumns(null, "public", getTableName(clazz), null);
                tableExists = rs.next();
            }

            while (tableExists) {
                String columnName = rs.getString("COLUMN_NAME");

                if (columnName.equalsIgnoreCase("autoFlushId")){
                    tableExists = rs.next();
                    continue;
                }

                Field field = getADeclaredField(clazz, columnName);
                field.setAccessible(true);
                Class<?> type = field.getType();
                if (isClassFlush(type) && field.get(entity) != null){
                    tableExists = rs.next();
                    continue;
                }

                columns.add("\""+columnName+"\"");

                tableExists = rs.next();
            }

            //TODO check references, if UUID same -> all fine, if not or nonexistent update.

            String setClause = columns.stream()
                    .map(c -> c + " = ?")
                    .collect(Collectors.joining(", "));

            String updateSql =
                    "UPDATE " + getTableName(clazz) +
                            " SET " + setClause +
                            " WHERE autoFlushId = ?";

            PreparedStatement insertStmt = connection.prepareStatement(updateSql);

            //TODO recursively store all storable to which we have a ptr.

            List<Object> values = new ArrayList<>();

            for (String column: columns){
                Field field = getADeclaredField(clazz, column.substring(1, column.length()-1));
                field.setAccessible(true);

                Object data = field.get(entity);
                values.add(data);
            }

            for (int i = 0; i < values.size(); i++) {
                if(values.get(i) == null) {
                    insertStmt.setNull(i + 1, Types.OTHER);
                }else if (mapJavaTypeToSQL(values.get(i).getClass()) != null){
                    insertStmt.setObject(i + 1, values.get(i)); // JDBC is 1-indexed
                }else{
                    insertStmt.setString(i + 1, serializeManager.serialize(values.get(i).getClass(), values.get(i)));
                }
            }
            insertStmt.setObject(values.size()+1, key);
            /*
            * update only when update is useful
            * */
            if (!columns.isEmpty()){
                insertStmt.executeUpdate();
            }

            /*
            * special case to update the array, because the list wrapper does direct, but Array can't
            * */
            for (Field field: clazz.getDeclaredFields()){
                if (!field.getType().isArray()){
                    continue;
                }
                Type fieldType = TypeUtils.parameterize(List.class, field.getType().getComponentType());

                if (!(fieldType instanceof ParameterizedType parameterizedType)) {
                    continue;
                }
                Type[] typeArgs = parameterizedType.getActualTypeArguments();
                Type elementType = typeArgs[0];
                if (!(elementType instanceof Class<?> clazz2)) {
                    continue;
                }
                if(!isClassFlush(clazz2)){
                    continue;
                }
                String listTableName = getTableName(clazz)+"_list_"+getTableName(clazz2);
                String name = field.getName();

                List<Object> internalList = new InternalListWrapper<>(listTableName, key, clazz2, name);

                /*
                * update the wrapper instead
                * */
                field.setAccessible(true);
                Object value = field.get(entity);

                int length = Array.getLength(value);
                for (int i = 0; i < length; i++) {
                    Object element = Array.get(value, i);
                    if (internalList.get(i) != element){
                        internalList.set(i, element);
                    }
                }
            }



        }catch (SQLException e){
            e.printStackTrace();
            throw new RuntimeException(e);
        } catch (NoSuchFieldException e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }

    }

    public static void clear(){
        instance = null;
    }

    public <T> T createRow(String groupName, String type, UuidFunction storeTableFunc, T entity){
        /*
         * flush to disk here
         * */
        assert entity != null;

        Class<T> clazz = (Class<T>) entity.getClass();

        assert isClassFlush(clazz) || ByteBuddyEnhanced.class.isAssignableFrom(clazz);

        try {
            /*
            * check if the table exists
            * */
            DatabaseSingleton.getInstance().checkSetupTable(groupName, type);

            /*
             * Store class in SQL
             * */
            UUID id = DatabaseSingleton.getInstance().store(entity, storeTableFunc);

            /*
             * override class so it contains a UUID
             * */
            Class<?> dynamicType = getBuddy(clazz, not(named("clone")));

            Objenesis objenesis = new ObjenesisStd();
            T obj  = (T) objenesis.newInstance(dynamicType);
            dynamicType.getField("autoFlushId").set(obj, id);
            return obj;

        } catch (Exception e) {
            e.printStackTrace();
            throw new RuntimeException(e);
        }
    }
}
