package com.dbboys.dialect.oracle;

import com.dbboys.dialect.common.OracleFamilyMetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.SysTable;
import com.dbboys.model.TableConstraint;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Oracle metadata repository. All shared logic lives in {@link OracleFamilyMetadataRepository};
 * only Oracle-specific SQL text and behavior remain here.
 */
public final class OracleMetadataRepository extends OracleFamilyMetadataRepository {
    private static final Logger log = LogManager.getLogger(OracleMetadataRepository.class);

    private static final String SQL_CURRENT_DATABASE = """
            select
                nvl(sys_context('USERENV', 'SERVICE_NAME'),
                    sys_context('USERENV', 'DB_NAME')) as dbname,
                username as owner,
                to_char(created, 'YYYY-MM-DD') as created_time,
                default_tablespace as dbspace,
                nvl(sys_context('USERENV', 'SERVICE_NAME'),
                    sys_context('USERENV', 'DB_NAME')) as service_name,
                sys_context('USERENV', 'LANGUAGE') as db_locale,
                nvl((select sum(bytes) from user_segments), 0) as schema_bytes
            from user_users
            """;

    private static final String SQL_USERS = """
            select username
            from all_users
            where username not in (
                'ANONYMOUS','APPQOSSYS','AUDSYS','CTXSYS','DBSFWUSER','DBSNMP','DIP','DMSYS','DVF','DVSYS',
                'FLOWS_FILES','GGSYS','GSMADMIN_INTERNAL','GSMCATUSER','GSMUSER','LBACSYS','MDDATA',
                'MDSYS','OJVMSYS','OLAPSYS','ORACLE_OCM','OUTLN','REMOTE_SCHEDULER_AGENT','SI_INFORMTN_SCHEMA',
                'SPATIAL_CSW_ADMIN_USR','SPATIAL_WFS_ADMIN_USR','SYS','SYS$UMF','SYSBACKUP','SYSDG',
                'SYSKM','SYSRAC','SYSTEM','WMSYS','XDB','XS$NULL','GSMROOTUSER','ORDDATA','ORDPLUGINS','ORDSYS'
            )
            order by username
            """;

    private static final String SQL_SESSION_SCHEMA_LIST_CONTEXT = """
            select
                nvl(sys_context('USERENV', 'SERVICE_NAME'),
                    sys_context('USERENV', 'DB_NAME')) as service_name,
                sys_context('USERENV', 'LANGUAGE') as db_locale
            from dual
            """;

    /** 模式列表需排除的内置系统账号（与 sqlUsers 用户管理列表相互独立）。 */
    private static final String SCHEMA_LIST_EXCLUDED_USERS = """
                'ANONYMOUS','APPQOSSYS','AUDSYS','CTXSYS','DBSFWUSER','DBSNMP','DIP','DVF','DVSYS',
                'GGSYS','GSMADMIN_INTERNAL','GSMCATUSER','GSMROOTUSER','GSMUSER','LBACSYS','MDDATA',
                'MDSYS','OJVMSYS','OLAPSYS','ORACLE_OCM','ORDDATA','ORDPLUGINS','ORDSYS',
                'OUTLN','REMOTE_SCHEDULER_AGENT','SI_INFORMTN_SCHEMA','SYS$UMF','SYSBACKUP','SYSDG',
                'SYSKM','SYSRAC','WMSYS','XDB','XS$NULL'
            """;

    private static final String SQL_USERS_WITH_SIZE = """
            select u.username, nvl(s.total_bytes, 0) as schema_bytes,
                   to_char(u.created, 'YYYY-MM-DD') as created_time
            from all_users u
            left join (
                select owner, sum(bytes) as total_bytes
                from dba_segments
                group by owner
            ) s on s.owner = u.username
            where u.username not in (
            """ + SCHEMA_LIST_EXCLUDED_USERS + """
            )
            order by u.username
            """;

    /** Schemas (excluding built-in Oracle system accounts) with creation date. */
    private static final String SQL_USERS_WITH_CREATED = """
            select username, to_char(created, 'YYYY-MM-DD') as created_time
            from all_users
            where username not in (
            """ + SCHEMA_LIST_EXCLUDED_USERS + """
            )
            order by username
            """;

    private static final String SQL_USERS_WITH_SIZE_ALL = """
            select u.username, nvl(s.total_bytes, 0) as schema_bytes,
                   to_char(u.created, 'YYYY-MM-DD') as created_time
            from all_users u
            left join (
                select owner, sum(bytes) as total_bytes
                from dba_segments
                group by owner
            ) s on s.owner = u.username
            order by u.username
            """;

    private static final String SQL_USERS_WITH_CREATED_ALL = """
            select username, to_char(created, 'YYYY-MM-DD') as created_time
            from all_users
            order by username
            """;

    private static final String SQL_SCHEMA_INFO = """
            select
                username as schema_name,
                to_char(created, 'YYYY-MM-DD') as created_time,
                nvl(sys_context('USERENV', 'SERVICE_NAME'),
                    sys_context('USERENV', 'DB_NAME')) as service_name,
                sys_context('USERENV', 'LANGUAGE') as db_locale
            from all_users
            where upper(username) = upper(?)
            """;

    private static final String SQL_TABLE_UNIQUE_CONSTRAINTS = """
            select c.constraint_name, cc.column_name, cc.position
            from all_constraints c
            left join all_cons_columns cc
              on cc.owner = c.owner
             and cc.constraint_name = c.constraint_name
             and cc.table_name = c.table_name
            where c.owner = ?
              and c.table_name = ?
              and c.constraint_type = 'U'
            order by c.constraint_name, cc.position
            """;

    private static final String SQL_TABLE_CHECK_CONSTRAINTS = """
            select c.constraint_name, c.search_condition_vc
            from all_constraints c
            where c.owner = ?
              and c.table_name = ?
              and c.constraint_type = 'C'
              and c.search_condition_vc is not null
            order by c.constraint_name
            """;

    private static final String SQL_USER_TABLES = """
            select
                t.owner,
                t.table_name,
                cast(null as varchar2(20)) as created_time,
                cast(null as varchar2(1)) as table_comment,
                cast(0 as number) as num_rows,
                cast(0 as number) as blocks,
                cast(null as varchar2(3)) as logging,
                cast(0 as number) as size_bytes
            from all_tables t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.table_name
             and o.object_type = 'TABLE'
            where t.owner = ?
            order by t.table_name
            """;

    /** Name-only index list: skips the all_ind_columns listagg aggregation and index statistics. */
    private static final String SQL_INDEXES = """
            select
                cast(? as varchar2(128)) as owner,
                i.index_name,
                i.table_name,
                i.index_type,
                i.uniqueness,
                cast(null as varchar2(1)) as index_cols,
                cast(0 as number) as blevel,
                cast(0 as number) as distinct_keys,
                cast(0 as number) as leaf_blocks,
                cast(0 as number) as size_bytes,
                nvl(i.status, 'VALID') as status
            from all_objects o
            join all_indexes i
              on i.owner = o.owner
             and i.index_name = o.object_name
            left join all_constraints c
              on c.owner = i.owner
             and c.index_name = i.index_name
             and c.constraint_type in ('P', 'U')
            where i.owner = ?
              and i.generated = 'N'
              and o.object_type = 'INDEX'
              and o.generated = 'N'
              and c.index_name is null
            order by i.index_name
            """;

    private static final String SQL_SEQUENCES = """
            select
                s.sequence_owner,
                s.sequence_name,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time,
                s.min_value,
                s.max_value,
                s.increment_by,
                s.cache_size,
                s.last_number,
                s.cycle_flag,
                s.order_flag
            from all_sequences s
            join all_objects o
              on o.owner = s.sequence_owner
             and o.object_name = s.sequence_name
             and o.object_type = 'SEQUENCE'
            where s.sequence_owner = ?
              and s.sequence_name not like 'ISEQ$$\\_%' escape '\\'
            order by s.sequence_name
            """;

    private static final String SQL_SYNONYMS = """
            select
                s.owner,
                s.synonym_name,
                s.table_owner,
                s.table_name,
                nvl(s.db_link, '') as db_link,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time
            from all_synonyms s
            join all_objects o
              on o.owner = s.owner
             and o.object_name = s.synonym_name
             and o.object_type = 'SYNONYM'
            where s.owner = ?
            order by s.synonym_name
            """;

    private static final String SQL_TRIGGERS = """
            select
                t.owner,
                t.trigger_name,
                t.table_name,
                trim(t.trigger_type || ' ' || t.triggering_event) as trigger_type,
                t.status
            from all_triggers t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.trigger_name
             and o.object_type = 'TRIGGER'
            where t.owner = ?
            order by t.trigger_name
            """;

    private static final String SQL_TRIGGER_DETAIL = """
            select
                t.owner,
                t.trigger_name,
                t.table_name,
                trim(t.trigger_type || ' ' || t.triggering_event) as trigger_type,
                t.status
            from all_triggers t
            where upper(t.owner) = upper(?)
              and upper(t.trigger_name) = upper(?)
            """;

    private static final String SQL_DICT_VIEW_COUNT = """
            select count(*)
            from dictionary
            """;

    private static final String SQL_DICT_VIEWS = """
            select table_name, comments
            from dictionary
            order by table_name
            """;

    private static final String SQL_VIEWS = """
            select
                v.owner,
                v.view_name,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time
            from all_views v
            join all_objects o
              on o.owner = v.owner
             and o.object_name = v.view_name
             and o.object_type = 'VIEW'
            where v.owner = ?
            order by v.view_name
            """;

    private static final String SQL_TYPE_COUNT = """
            select count(*)
            from all_types
            where owner = ?
            """;

    private static final String SQL_TYPES = """
            select t.type_name, t.owner, t.typecode
            from all_types t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.type_name
             and o.object_type = 'TYPE'
            where t.owner = ?
            order by t.type_name
            """;

    @Override
    protected String dialectName() {
        return "ORACLE";
    }

    @Override
    protected String sqlCurrentDatabase() {
        return SQL_CURRENT_DATABASE;
    }

    @Override
    protected String sqlUsers() {
        return SQL_USERS;
    }

    @Override
    protected String sqlSessionSchemaListContext() {
        return SQL_SESSION_SCHEMA_LIST_CONTEXT;
    }

    @Override
    protected String sqlUsersWithSize() {
        return com.dbboys.infra.config.SystemMetadataFilter.isShowSystemMetadata()
                ? SQL_USERS_WITH_SIZE_ALL : SQL_USERS_WITH_SIZE;
    }

    @Override
    protected String sqlUsersWithCreated() {
        return com.dbboys.infra.config.SystemMetadataFilter.isShowSystemMetadata()
                ? SQL_USERS_WITH_CREATED_ALL : SQL_USERS_WITH_CREATED;
    }

    @Override
    protected String sqlSchemaInfo() {
        return SQL_SCHEMA_INFO;
    }

    @Override
    protected String sqlUserTables() {
        return SQL_USER_TABLES;
    }

    @Override
    protected String sqlIndexes() {
        return SQL_INDEXES;
    }

    @Override
    protected boolean supportsOracleMaintainedFilter() {
        return true;
    }

    @Override
    protected String sqlSequences() {
        return SQL_SEQUENCES;
    }

    @Override
    protected String sqlSynonyms() {
        return SQL_SYNONYMS;
    }

    @Override
    protected String sqlTriggers() {
        return SQL_TRIGGERS;
    }

    @Override
    protected String sqlTriggerDetail() {
        return SQL_TRIGGER_DETAIL;
    }

    @Override
    protected String sqlDictViewCount() {
        return SQL_DICT_VIEW_COUNT;
    }

    @Override
    protected String sqlViews() {
        return SQL_VIEWS;
    }

    @Override
    protected String sqlTypeCount() {
        return SQL_TYPE_COUNT;
    }

    @Override
    protected String sqlTypes() {
        return SQL_TYPES;
    }

    @Override
    public List<SysTable> getSystemTables(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(SQL_DICT_VIEWS, null, rs -> {
            SysTable st = new SysTable(rs.getString("table_name"));
            st.setTableCatalog("SYS");
            st.setTableOwner("SYS");
            st.setTableComm(blankToEmpty(rs.getString("comments")));
            st.setTableTypeCode("view");
            return st;
        });
    }

    @Override
    public List<TableConstraint> getTableConstraints(Connection conn, String tableName)
            throws SQLException {
        if (conn == null || tableName == null || tableName.isBlank()) {
            return List.of();
        }
        String raw = tableName.trim();
        int dot = raw.lastIndexOf('.');
        String table = (dot >= 0 ? raw.substring(dot + 1) : raw)
                .replace("\"", "").trim().toUpperCase(java.util.Locale.ROOT);
        String schema = dot > 0
                ? raw.substring(0, dot).replace("\"", "").trim()
                : currentSchema(conn);
        Map<String, List<String>> columns = new LinkedHashMap<>();
        SqlRunner runner = new SqlRunner(conn, 30);
        runner.query(SQL_TABLE_UNIQUE_CONSTRAINTS, List.of(schema, table), rs -> {
                    String name = rs.getString("constraint_name");
                    String column = rs.getString("column_name");
                    if (name != null && column != null && !column.isBlank()) {
                        columns.computeIfAbsent(name, ignored -> new ArrayList<>())
                                .add(column.trim());
                    }
                    return null;
                });
        List<TableConstraint> result = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : columns.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                result.add(new TableConstraint(entry.getKey(), entry.getValue(),
                        "UNIQUE (" + String.join(", ", entry.getValue()) + ")"));
            }
        }
        runner.query(SQL_TABLE_CHECK_CONSTRAINTS, List.of(schema, table), rs -> {
            String name = rs.getString("constraint_name");
            String condition = rs.getString("search_condition_vc");
            if (name != null && condition != null && !condition.isBlank()) {
                result.add(new TableConstraint(name, List.of(),
                        "CHECK (" + condition.trim() + ")"));
            }
            return null;
        });
        return result;
    }

    @Override
    protected String currentSchema(Connection conn) throws SQLException {
        try {
            String schema = conn.getSchema();
            if (schema != null && !schema.isBlank()) {
                return schema;
            }
        } catch (Exception ignored) {
            log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        SqlRunner runner = runner(conn);
        String schema = runner.queryOne(SQL_CURRENT_SCHEMA, null, rs -> rs.getString(1));
        return blankToFallback(schema, "ORACLE");
    }

    /** Oracle ORA-00942 when referencing a dictionary view the account cannot see (often reported as missing object). */
    @Override
    protected boolean isOra942ObjectNotExists(Throwable t) {
        while (t != null) {
            if (t instanceof SQLException se && se.getErrorCode() == 942) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    @Override
    protected void applyCurrentSchema(Connection conn, String databaseName) throws SQLException {
        if (conn == null || databaseName == null || databaseName.isBlank()) {
            return;
        }
        String quotedSchema = "\"" + databaseName.replace("\"", "\"\"") + "\"";
        try (var stmt = conn.createStatement()) {
            stmt.execute("alter session set current_schema = " + quotedSchema);
        }
    }
}
