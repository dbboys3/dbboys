package com.dbboys.dialect.common;

import com.dbboys.core.MetadataRepository;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.model.CatalogNode;
import com.dbboys.model.ColumnsInfo;
import com.dbboys.model.DBPackage;
import com.dbboys.model.Database;
import com.dbboys.model.Function;
import com.dbboys.model.ForeignKey;
import com.dbboys.model.Index;
import com.dbboys.model.MetadataObjectKind;
import com.dbboys.model.MetadataObjectRef;
import com.dbboys.model.Queue;
import com.dbboys.model.Schema;
import com.dbboys.model.Type;
import com.dbboys.model.Procedure;
import com.dbboys.model.Sequence;
import com.dbboys.model.Synonym;
import com.dbboys.model.SysTable;
import com.dbboys.model.Table;
import com.dbboys.model.TableConstraint;
import com.dbboys.model.Trigger;
import com.dbboys.model.User;
import com.dbboys.model.View;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Shared metadata implementation for the Oracle family of dialects (Oracle, Dameng).
 * Dialect differences are isolated behind the hook methods below; everything else is verbatim shared.
 */
public abstract class OracleFamilyMetadataRepository implements MetadataRepository {
    private static final Logger logger = LogManager.getLogger(OracleFamilyMetadataRepository.class);
    private static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 300;
    private static final String ZERO_SIZE = "0B";
    private static final int FLAGS = 16384;
    private static final int PROC_FLAGS = 4;

    // ------------------------------------------------------------------
    // Dialect hooks
    // ------------------------------------------------------------------

    /** Product name used as schema/database fallback ({@code "ORACLE"} / {@code "DAMENG"}). */
    protected abstract String dialectName();

    /** Resolves the current schema; dialects differ in JDBC-first vs query-first order. */
    protected abstract String currentSchema(Connection conn) throws SQLException;

    /** True when the error means a probed dictionary view/object is missing (ORA-00942 and dialect equivalents). */
    protected abstract boolean isOra942ObjectNotExists(Throwable t);

    /** Switches the session current schema (behind {@link #changeDatabase}/{@link #setDatabase}). */
    protected abstract void applyCurrentSchema(Connection conn, String databaseName) throws SQLException;

    /** Instance info query behind {@code loadCurrentDatabase}. */
    protected abstract String sqlCurrentDatabase();

    /** Non-system schema names. */
    protected abstract String sqlUsers();

    /** Session service-name / locale probe for the schema list. */
    protected abstract String sqlSessionSchemaListContext();

    /** Schemas with total segment size. */
    protected abstract String sqlUsersWithSize();

    /** Schemas with creation date. */
    protected abstract String sqlUsersWithCreated();

    /** Single-schema info row behind {@code loadSchemaInfo}. */
    protected abstract String sqlSchemaInfo();

    /** User tables of a schema. */
    protected abstract String sqlUserTables();

    /** Indexes of a schema; defaults to the rich variant (columns + stats), dialects may override with a name-only list. */
    protected String sqlIndexes() {
        return SQL_INDEXES_WITHOUT_SEGMENT_BYTES;
    }

    /** Sequences of a schema. */
    protected abstract String sqlSequences();

    /** Synonyms of a schema. */
    protected abstract String sqlSynonyms();

    /** Triggers of a schema. */
    protected abstract String sqlTriggers();

    /** Single trigger detail. */
    protected abstract String sqlTriggerDetail();

    /** Data-dictionary view count (system objects). */
    protected abstract String sqlDictViewCount();

    /** Views of a schema. */
    protected abstract String sqlViews();

    /** Object-type count of a schema. */
    protected abstract String sqlTypeCount();

    /** Object types of a schema. */
    protected abstract String sqlTypes();

    /** Oracle overrides to true: hide Oracle-maintained objects (AQ$_, LOGMNR_, MVIEW$_ADV_, REPCAT$_*, ... under e.g. SYSTEM) from schema object lists and migration lists. */
    protected boolean supportsOracleMaintainedFilter() {
        return false;
    }

    /** Per-connection probe result: all_objects.oracle_maintained exists (Oracle 12c+). */
    private final Map<Connection, Boolean> oracleMaintainedSupport =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Hides Oracle-maintained objects via a NOT EXISTS probe on {@code all_objects}
     * (the only dictionary view carrying {@code oracle_maintained} across releases;
     * probed once per connection, pre-12c releases pass through unfiltered).
     */
    private String filterOracleMaintained(Connection conn, String baseSql,
                                          String objectType, String ownerExpr, String nameExpr) {
        if (!supportsOracleMaintainedFilter(conn)) {
            return baseSql;
        }
        return injectFilter(baseSql, " and not exists (select 1 from all_objects som"
                + " where som.owner = " + ownerExpr
                + " and som.object_name = " + nameExpr
                + " and som.object_type = '" + objectType + "'"
                + " and som.oracle_maintained = 'Y')");
    }

    /** Variant for queries reading all_objects directly: plain predicate on the given alias. */
    private String filterOracleMaintainedOnAllObjects(Connection conn, String baseSql, String alias) {
        if (!supportsOracleMaintainedFilter(conn)) {
            return baseSql;
        }
        return injectFilter(baseSql, " and " + alias + ".oracle_maintained = 'N'");
    }

    private boolean supportsOracleMaintainedFilter(Connection conn) {
        if (!supportsOracleMaintainedFilter()) {
            return false;
        }
        return oracleMaintainedSupport.computeIfAbsent(conn, key -> {
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("select oracle_maintained from all_objects where 1 = 0")) {
                return true;
            } catch (SQLException e) {
                logger.error("Exception caught and handled by fallback (no rethrow)", e);
                return false;
            }
        });
    }

    /** Inserts the filter into the outer WHERE: before the trailing ORDER BY when present, else at the end. */
    private static String injectFilter(String baseSql, String filter) {
        int orderByIndex = baseSql.lastIndexOf("order by");
        if (orderByIndex < 0) {
            return baseSql + filter + "\n";
        }
        return baseSql.substring(0, orderByIndex) + filter + "\n" + baseSql.substring(orderByIndex);
    }

    /** Oracle AQ queue tables are exposed as ALL_TABLES rows but belong to the queue folder. */
    private boolean excludesAqQueueTableArtifacts() {
        return "ORACLE".equalsIgnoreCase(dialectName());
    }

    private String excludeAqQueueTables(String baseSql, String ownerExpr, String tableExpr) {
        if (!excludesAqQueueTableArtifacts()) {
            return baseSql;
        }
        return injectFilter(baseSql, " and not exists (select 1 from all_queue_tables qt"
                + " where qt.owner = " + ownerExpr
                + " and qt.queue_table = " + tableExpr + ")"
                // Legacy/manual AQ cleanup can leave the backing table without an ALL_QUEUE_TABLES row;
                // Oracle still leaves the AQ$<table> companion view behind.
                + " and not exists (select 1 from all_objects aq"
                + " where aq.owner = " + ownerExpr
                + " and aq.object_type = 'VIEW'"
                + " and aq.object_name = 'AQ$' || " + tableExpr + ")");
    }

    private String excludeAqQueueTableViews(String baseSql, String viewExpr) {
        if (!excludesAqQueueTableArtifacts()) {
            return baseSql;
        }
        return injectFilter(baseSql, " and " + viewExpr + " not like 'AQ$%'");
    }

    private static boolean isAqQueueViewName(String viewName) {
        return viewName != null && viewName.trim().toUpperCase(Locale.ROOT).startsWith("AQ$");
    }

    protected static final String SQL_CURRENT_SCHEMA = """
            select sys_context('USERENV', 'CURRENT_SCHEMA') from dual
            """;

    /** User-defined table-level UNIQUE and CHECK constraints, including unnamed constraints. */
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
            select c.constraint_name, c.search_condition
            from all_constraints c
            where c.owner = ?
              and c.table_name = ?
              and c.constraint_type = 'C'
              and c.search_condition is not null
            order by c.constraint_name
            """;

    private static final String SQL_SESSION_USER = """
            select user from dual
            """;

    /** Logged-in user's segments only; used as last resort when not browsing own schema. */
    private static final String SQL_USER_TABLES_SIZE = """
            select nvl(sum(s.bytes), 0)
            from user_segments s
            where s.segment_type like 'TABLE%%' or s.segment_type = 'NESTED TABLE'
            """;

    private static final String SQL_DBA_TABLE_SEGMENTS_SUM_BY_OWNER = """
            select nvl(sum(s.bytes), 0)
            from dba_segments s
            where s.owner = ?
              and (s.segment_type like 'TABLE%%' or s.segment_type = 'NESTED TABLE')
            """;

    private static final String SQL_ALL_TABLE_SEGMENTS_SUM_BY_OWNER = """
            select nvl(sum(s.bytes), 0)
            from all_segments s
            where s.owner = ?
              and (s.segment_type like 'TABLE%%' or s.segment_type = 'NESTED TABLE')
            """;

    /**
     * Table folder list: avoid {@code ALL_SEGMENTS}/{@code USER_SEGMENTS} (full scan + group by per schema — very slow).
     * Row size uses {@code blocks * 8192} as a coarse estimate (default block size; single-table DDL still uses exact segments).
     */
    /**
     * Minimal fallback if a dictionary join is not visible (ORA-00942); still avoids segment views.
     */
    private static final String SQL_USER_TABLES_MINIMAL_FALLBACK = """
            select
                t.owner,
                t.table_name,
                cast(null as varchar2(20)) as created_time,
                cast(null as varchar2(1)) as table_comment,
                nvl(t.num_rows, 0) as num_rows,
                nvl(t.blocks, 0) as blocks,
                nvl(t.logging, 'YES') as logging,
                (nvl(t.blocks, 0) * 8192) as size_bytes
            from all_tables t
            where t.owner = ?
            order by t.table_name
            """;

    private static final String SQL_USER_TABLES_DETAILED = """
            select
                t.owner,
                t.table_name,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time,
                nvl(tc.comments, '') as table_comment,
                nvl(t.num_rows, 0) as num_rows,
                nvl(t.blocks, 0) as blocks,
                nvl(t.logging, 'YES') as logging,
                nvl(s.bytes, 0) as size_bytes
            from all_tables t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.table_name
             and o.object_type = 'TABLE'
            left join all_tab_comments tc
              on tc.owner = t.owner
             and tc.table_name = t.table_name
            left join (
                select segment_name, sum(bytes) as bytes
                from all_segments
                where owner = ?
                  and (segment_type like 'TABLE%%' or segment_type = 'NESTED TABLE')
                group by segment_name
            ) s
              on s.segment_name = t.table_name
            where t.owner = ?
            order by t.table_name
            """;

    private static final String SQL_USER_TABLES_DETAILED_BLOCK_SIZE = """
            select
                t.owner,
                t.table_name,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time,
                nvl(tc.comments, '') as table_comment,
                nvl(t.num_rows, 0) as num_rows,
                nvl(t.blocks, 0) as blocks,
                nvl(t.logging, 'YES') as logging,
                (nvl(t.blocks, 0) * 8192) as size_bytes
            from all_tables t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.table_name
             and o.object_type = 'TABLE'
            left join all_tab_comments tc
              on tc.owner = t.owner
             and tc.table_name = t.table_name
            where t.owner = ?
            order by t.table_name
            """;

    private static final String SQL_TABLE_DETAIL = """
            select
                t.owner,
                t.table_name,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time,
                nvl(tc.comments, '') as table_comment,
                nvl(t.num_rows, 0) as num_rows,
                nvl(t.blocks, 0) as blocks,
                nvl(t.logging, 'YES') as logging,
                nvl(s.bytes, 0) as size_bytes
            from all_tables t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.table_name
             and o.object_type = 'TABLE'
            left join all_tab_comments tc
              on tc.owner = t.owner
             and tc.table_name = t.table_name
            left join (
                select segment_name, sum(bytes) as bytes
                from all_segments
                where owner = ?
                  and (segment_type like 'TABLE%%' or segment_type = 'NESTED TABLE')
                group by segment_name
            ) s
              on s.segment_name = t.table_name
            where t.owner = ?
              and t.table_name = ?
            """;

    private static final String SQL_TABLE_DETAIL_VIA_USER_SEGMENTS = """
            select
                t.owner,
                t.table_name,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time,
                nvl(tc.comments, '') as table_comment,
                nvl(t.num_rows, 0) as num_rows,
                nvl(t.blocks, 0) as blocks,
                nvl(t.logging, 'YES') as logging,
                nvl(s.bytes, 0) as size_bytes
            from all_tables t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.table_name
             and o.object_type = 'TABLE'
            left join all_tab_comments tc
              on tc.owner = t.owner
             and tc.table_name = t.table_name
            left join (
                select segment_name, sum(bytes) as bytes
                from user_segments
                where segment_type like 'TABLE%%' or segment_type = 'NESTED TABLE'
                group by segment_name
            ) s
              on s.segment_name = t.table_name
            where t.owner = ?
              and t.table_name = ?
            """;

    private static final String SQL_TABLE_DETAIL_WITHOUT_SEGMENT_BYTES = """
            select
                t.owner,
                t.table_name,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time,
                nvl(tc.comments, '') as table_comment,
                nvl(t.num_rows, 0) as num_rows,
                nvl(t.blocks, 0) as blocks,
                nvl(t.logging, 'YES') as logging,
                cast(0 as number) as size_bytes
            from all_tables t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.table_name
             and o.object_type = 'TABLE'
            left join all_tab_comments tc
              on tc.owner = t.owner
             and tc.table_name = t.table_name
            where t.owner = ?
              and t.table_name = ?
            """;

    /** Same row shape as detail queries; coarse size from blocks (aligned with SQL_USER_TABLES) when all_segments is unavailable. */
    private static final String SQL_TABLE_DETAIL_BLOCK_SIZE_ESTIMATE = """
            select
                t.owner,
                t.table_name,
                to_char(o.created, 'YYYY-MM-DD HH24:MI:SS') as created_time,
                nvl(tc.comments, '') as table_comment,
                nvl(t.num_rows, 0) as num_rows,
                nvl(t.blocks, 0) as blocks,
                nvl(t.logging, 'YES') as logging,
                (nvl(t.blocks, 0) * 8192) as size_bytes
            from all_tables t
            join all_objects o
              on o.owner = t.owner
             and o.object_name = t.table_name
             and o.object_type = 'TABLE'
            left join all_tab_comments tc
              on tc.owner = t.owner
             and tc.table_name = t.table_name
            where t.owner = ?
              and t.table_name = ?
            """;

    private static final String SQL_TABLE_COMMENT = """
            select nvl(comments, '')
            from all_tab_comments
            where owner = ?
              and table_name = ?
            """;

    private static final String SQL_COLUMNS = """
            select
                c.data_default as default_value,
                c.column_id,
                c.column_name,
                c.data_type,
                c.virtual_column,
                -- char_length 对非字符类型是 0 而非 NULL（如 RAW），nvl 不会落到 data_length，须按 >0 判断
                case when c.char_length > 0 then c.char_length else c.data_length end as column_length,
                case
                    when c.data_type in ('CHAR', 'NCHAR', 'VARCHAR2', 'NVARCHAR2')
                        then case when c.char_length > 0 then c.char_length else c.data_length end
                    else nvl(c.data_precision, 0)
                end as precision_value,
                nvl(c.data_scale, 0) as scale_value,
                c.nullable,
                case when pk.column_name is not null then 1 else 0 end as is_pk,
                nvl(cc.comments, '') as comments
            from all_tab_cols c
            left join all_col_comments cc
              on cc.owner = c.owner
             and cc.table_name = c.table_name
             and cc.column_name = c.column_name
            left join (
                select acc.owner, acc.table_name, acc.column_name
                from all_cons_columns acc
                join all_constraints ac
                  on ac.owner = acc.owner
                 and ac.table_name = acc.table_name
                 and ac.constraint_name = acc.constraint_name
                where ac.constraint_type = 'P'
                  and acc.owner = ?
                  and acc.table_name = ?
            ) pk
              on pk.owner = c.owner
             and pk.table_name = c.table_name
             and pk.column_name = c.column_name
            where c.owner = ?
              and c.table_name = ?
              and c.hidden_column = 'NO'
            order by c.column_id
            """;

    private static final String SQL_FOREIGN_KEYS_BY_OWNER = """
            select c.constraint_name,
                   c.table_name,
                   r.table_name as ref_table_name,
                   cc.column_name,
                   rcc.column_name as ref_column_name,
                   cc.position,
                   c.delete_rule
            from all_constraints c
            join all_constraints r
              on r.owner = c.r_owner
             and r.constraint_name = c.r_constraint_name
            join all_cons_columns cc
              on cc.owner = c.owner
             and cc.constraint_name = c.constraint_name
             and cc.table_name = c.table_name
            join all_cons_columns rcc
              on rcc.owner = r.owner
             and rcc.constraint_name = r.constraint_name
             and rcc.table_name = r.table_name
             and rcc.position = cc.position
            where c.owner = ?
              and c.constraint_type = 'R'
              and c.status = 'ENABLED'
            order by c.constraint_name, cc.position
            """;

    private static final String SQL_USER_FOREIGN_KEYS_BY_TABLE = """
            select c.constraint_name,
                   c.table_name,
                   r.table_name as ref_table_name,
                   cc.column_name,
                   rcc.column_name as ref_column_name,
                   cc.position,
                   c.delete_rule
            from user_constraints c
            join user_constraints r
              on r.constraint_name = c.r_constraint_name
            join user_cons_columns cc
              on cc.constraint_name = c.constraint_name
            join user_cons_columns rcc
              on rcc.constraint_name = r.constraint_name
             and rcc.position = cc.position
            where c.table_name = ?
              and c.constraint_type = 'R'
              and c.status = 'ENABLED'
            order by c.constraint_name, cc.position
            """;

    private static final String SQL_FOREIGN_KEYS_BY_TABLE = """
            select c.constraint_name,
                   c.table_name,
                   r.table_name as ref_table_name,
                   cc.column_name,
                   rcc.column_name as ref_column_name,
                   cc.position,
                   c.delete_rule
            from all_constraints c
            join all_constraints r
              on r.owner = c.r_owner
             and r.constraint_name = c.r_constraint_name
            join all_cons_columns cc
              on cc.owner = c.owner
             and cc.constraint_name = c.constraint_name
             and cc.table_name = c.table_name
            join all_cons_columns rcc
              on rcc.owner = r.owner
             and rcc.constraint_name = r.constraint_name
             and rcc.table_name = r.table_name
             and rcc.position = cc.position
            where c.owner = ?
              and c.table_name = ?
              and c.constraint_type = 'R'
              and c.status = 'ENABLED'
            order by c.constraint_name, cc.position
            """;

    private static final String SQL_FOREIGN_KEY_REFERENCES_BY_OWNER = """
            select c.constraint_name,
                   c.table_name
            from all_constraints c
            where c.owner = ?
              and c.constraint_type = 'R'
            order by c.table_name, c.constraint_name
            """;

    private static final String SQL_FOREIGN_KEY_REFERENCES_BY_OWNER_FILTERED = """
            select c.constraint_name,
                   c.table_name
            from all_constraints c
            left join all_objects o
              on o.owner = c.owner
             and o.object_name = c.table_name
             and o.object_type = 'TABLE'
             and o.oracle_maintained = 'Y'
            where c.owner = ?
              and c.constraint_type = 'R'
              and o.object_name is null
            order by c.table_name, c.constraint_name
            """;

    private static final String SQL_USER_FOREIGN_KEY_REFERENCES = """
            select constraint_name,
                   table_name
            from user_constraints
            where constraint_type = 'R'
            order by table_name, constraint_name
            """;

    private static final String SQL_USER_FOREIGN_KEY_REFERENCES_FILTERED = """
            select c.constraint_name,
                   c.table_name
            from user_constraints c
            left join user_objects o
              on o.object_name = c.table_name
             and o.object_type = 'TABLE'
             and o.oracle_maintained = 'Y'
            where c.constraint_type = 'R'
              and o.object_name is null
            order by c.table_name, c.constraint_name
            """;

    /** 单表索引清单（粘贴建表用）：只查宿主表的索引，避免全模式 all_ind_columns 聚合。 */
    private static final String SQL_TABLE_INDEXES = """
            select
                i.owner,
                i.index_name,
                i.table_name,
                i.index_type,
                i.uniqueness,
                nvl(cols.index_cols, '') as index_cols,
                nvl(i.blevel, 0) as blevel,
                nvl(i.distinct_keys, 0) as distinct_keys,
                nvl(i.leaf_blocks, 0) as leaf_blocks,
                cast(0 as number) as size_bytes,
                nvl(i.status, 'VALID') as status
            from all_indexes i
            left join (
                select index_owner, index_name,
                       listagg(column_name, ',') within group (order by column_position) as index_cols
                from all_ind_columns
                where table_owner = ?
                  and table_name = ?
                group by index_owner, index_name
            ) cols
              on cols.index_owner = i.owner
             and cols.index_name = i.index_name
            where i.table_owner = ?
              and i.table_name = ?
              and i.generated = 'N'
              and not exists (
                  select 1
                  from all_objects o
                  where o.owner = i.owner
                    and o.object_name = i.index_name
                    and o.object_type = 'INDEX'
                    and o.generated = 'Y'
              )
              and not exists (
                  select 1
                  from all_constraints c
                  where c.owner = i.owner
                    and c.index_name = i.index_name
                    and c.constraint_type in ('P', 'U')
              )
            order by i.index_name
            """;

    private static final String SQL_INDEX_SIZE = """
            select nvl(sum(bytes), 0)
            from user_segments
            where segment_type like 'INDEX%%'
            """;

    private static final String SQL_DBA_INDEX_SEGMENTS_SUM_BY_OWNER = """
            select nvl(sum(bytes), 0)
            from dba_segments
            where owner = ?
              and segment_type like 'INDEX%%'
            """;

    private static final String SQL_ALL_INDEX_SEGMENTS_SUM_BY_OWNER = """
            select nvl(sum(bytes), 0)
            from all_segments
            where owner = ?
              and segment_type like 'INDEX%%'
            """;

    private static final String SQL_INDEXES = """
            select
                i.owner,
                i.index_name,
                i.table_name,
                i.index_type,
                i.uniqueness,
                nvl(cols.index_cols, '') as index_cols,
                nvl(i.blevel, 0) as blevel,
                nvl(i.distinct_keys, 0) as distinct_keys,
                nvl(i.leaf_blocks, 0) as leaf_blocks,
                nvl(s.bytes, 0) as size_bytes,
                nvl(i.status, 'VALID') as status
            from all_indexes i
            left join (
                select index_owner, index_name,
                       listagg(column_name, ',') within group (order by column_position) as index_cols
                from all_ind_columns
                group by index_owner, index_name
            ) cols
              on cols.index_owner = i.owner
             and cols.index_name = i.index_name
            left join (
                select segment_name, sum(bytes) as bytes
                from all_segments
                where owner = ?
                  and segment_type like 'INDEX%%'
                group by segment_name
            ) s
              on s.segment_name = i.index_name
            where i.owner = ?
              and i.generated = 'N'
              and not exists (
                  select 1
                  from all_objects o
                  where o.owner = i.owner
                    and o.object_name = i.index_name
                    and o.object_type = 'INDEX'
                    and o.generated = 'Y'
              )
              and not exists (
                  select 1
                  from all_constraints c
                  where c.owner = i.owner
                    and c.index_name = i.index_name
                    and c.constraint_type in ('P', 'U')
              )
            order by i.index_name
            """;

    private static final String SQL_INDEXES_VIA_USER_SEGMENTS = """
            select
                i.owner,
                i.index_name,
                i.table_name,
                i.index_type,
                i.uniqueness,
                nvl(cols.index_cols, '') as index_cols,
                nvl(i.blevel, 0) as blevel,
                nvl(i.distinct_keys, 0) as distinct_keys,
                nvl(i.leaf_blocks, 0) as leaf_blocks,
                nvl(s.bytes, 0) as size_bytes,
                nvl(i.status, 'VALID') as status
            from all_indexes i
            left join (
                select index_owner, index_name,
                       listagg(column_name, ',') within group (order by column_position) as index_cols
                from all_ind_columns
                group by index_owner, index_name
            ) cols
              on cols.index_owner = i.owner
             and cols.index_name = i.index_name
            left join (
                select segment_name, sum(bytes) as bytes
                from user_segments
                where segment_type like 'INDEX%%'
                group by segment_name
            ) s
              on s.segment_name = i.index_name
            where i.owner = ?
              and i.generated = 'N'
              and not exists (
                  select 1
                  from all_objects o
                  where o.owner = i.owner
                    and o.object_name = i.index_name
                    and o.object_type = 'INDEX'
                    and o.generated = 'Y'
              )
              and not exists (
                  select 1
                  from all_constraints c
                  where c.owner = i.owner
                    and c.index_name = i.index_name
                    and c.constraint_type in ('P', 'U')
              )
            order by i.index_name
            """;

    private static final String SQL_INDEXES_WITHOUT_SEGMENT_BYTES = """
            select
                i.owner,
                i.index_name,
                i.table_name,
                i.index_type,
                i.uniqueness,
                nvl(cols.index_cols, '') as index_cols,
                nvl(i.blevel, 0) as blevel,
                nvl(i.distinct_keys, 0) as distinct_keys,
                nvl(i.leaf_blocks, 0) as leaf_blocks,
                cast(0 as number) as size_bytes,
                nvl(i.status, 'VALID') as status
            from all_indexes i
            left join (
                select index_owner, index_name,
                       listagg(column_name, ',') within group (order by column_position) as index_cols
                from all_ind_columns
                where index_owner = ?
                group by index_owner, index_name
            ) cols
              on cols.index_owner = i.owner
             and cols.index_name = i.index_name
            where i.owner = ?
              and i.generated = 'N'
              and not exists (
                  select 1
                  from all_objects o
                  where o.owner = i.owner
                    and o.object_name = i.index_name
                    and o.object_type = 'INDEX'
                    and o.generated = 'Y'
              )
              and not exists (
                  select 1
                  from all_constraints c
                  where c.owner = i.owner
                    and c.index_name = i.index_name
                    and c.constraint_type in ('P', 'U')
              )
            order by i.index_name
            """;

    private static final String SQL_SYSTEM_TABLE_REFERENCES = """
            select table_name
            from dictionary
            order by table_name
            """;

    private static final String SQL_SEQUENCE_REFERENCES_BY_OWNER = """
            select object_name
            from all_objects
            where owner = ?
              and object_type = 'SEQUENCE'
              and oracle_maintained = 'N'
              and object_name not like 'ISEQ$$\\_%' escape '\\'
            order by object_name
            """;

    private static final String SQL_SEQUENCE_REFERENCES_BASIC = """
            select object_name
            from all_objects
            where owner = ?
              and object_type = 'SEQUENCE'
              and object_name not like 'ISEQ$$\\_%' escape '\\'
            order by object_name
            """;

    private static final String SQL_TRIGGER_REFERENCES_BY_OWNER = """
            select t.trigger_name, t.table_name
            from all_objects o
            join all_triggers t
              on t.owner = o.owner
             and t.trigger_name = o.object_name
            where o.owner = ?
              and o.object_type = 'TRIGGER'
              and o.oracle_maintained = 'N'
            order by t.trigger_name
            """;

    private static final String SQL_TRIGGER_REFERENCES_BASIC = """
            select trigger_name, table_name
            from all_triggers t
            where t.owner = ?
            order by t.trigger_name
            """;

    private static final String SQL_OBJECT_REFERENCES_BY_OWNER = """
            select object_name
            from all_objects
            where owner = ?
              and object_type = ?
              and oracle_maintained = 'N'
            order by object_name
            """;

    private static final String SQL_OBJECT_REFERENCES_BASIC = """
            select object_name
            from all_objects
            where owner = ?
              and object_type = ?
            order by object_name
            """;

    private static final String SQL_USER_OBJECT_REFERENCES = """
            select object_name
            from user_objects
            where object_type = ?
              and oracle_maintained = 'N'
            order by object_name
            """;

    private static final String SQL_USER_OBJECT_REFERENCES_BASIC = """
            select object_name
            from user_objects
            where object_type = ?
            order by object_name
            """;

    private static final String SQL_USER_SEQUENCE_REFERENCES = """
            select object_name
            from user_objects
            where object_type = 'SEQUENCE'
              and oracle_maintained = 'N'
              and object_name not like 'ISEQ$$\\_%' escape '\\'
            order by object_name
            """;

    private static final String SQL_USER_SEQUENCE_REFERENCES_BASIC = """
            select object_name
            from user_objects
            where object_type = 'SEQUENCE'
              and object_name not like 'ISEQ$$\\_%' escape '\\'
            order by object_name
            """;

    private static final String SQL_USER_TRIGGER_REFERENCES = """
            select t.trigger_name, t.table_name
            from user_objects o
            join user_triggers t
              on t.trigger_name = o.object_name
            where o.object_type = 'TRIGGER'
              and o.oracle_maintained = 'N'
            order by t.trigger_name
            """;

    private static final String SQL_INDEX_REFERENCES_BY_OWNER = """
            select i.index_name,
                   i.table_name
            from all_objects o
            join all_indexes i
              on i.owner = o.owner
             and i.index_name = o.object_name
            left join all_constraints c
              on c.owner = i.owner
             and c.index_name = i.index_name
             and c.constraint_type in ('P', 'U')
            where o.owner = ?
              and o.object_type = 'INDEX'
              and o.generated = 'N'
              and o.oracle_maintained = 'N'
              and c.index_name is null
            order by i.index_name
            """;

    private static final String SQL_INDEX_REFERENCES_BY_OWNER_BASIC = """
            select i.index_name,
                   i.table_name
            from all_indexes i
            left join all_constraints c
              on c.owner = i.owner
             and c.index_name = i.index_name
             and c.constraint_type in ('P', 'U')
            where i.owner = ?
              and i.generated = 'N'
              and c.index_name is null
            order by i.index_name
            """;

    private static final String SQL_ORACLE_AQ_ARTIFACTS = """
            select queue_table as object_name, 0 as artifact_kind
            from all_queue_tables
            where owner = ?
            union all
            select view_name as object_name, 1 as artifact_kind
            from all_views
            where owner = ?
              and view_name like 'AQ$%'
            order by object_name
            """;

    private static final String SQL_USER_INDEX_REFERENCES = """
            select i.index_name,
                   i.table_name
            from user_objects o
            join user_indexes i
              on i.index_name = o.object_name
            left join user_constraints c
              on c.index_name = i.index_name
             and c.constraint_type in ('P', 'U')
            where o.object_type = 'INDEX'
              and o.generated = 'N'
              and o.oracle_maintained = 'N'
              and c.index_name is null
            order by i.index_name
            """;

    private static final String SQL_INDEX_COUNT = """
            select count(*)
            from all_objects o
            left join all_constraints c
              on c.owner = o.owner
             and c.index_name = o.object_name
             and c.constraint_type in ('P', 'U')
            where o.owner = ?
              and o.object_type = 'INDEX'
              and o.generated = 'N'
              and o.oracle_maintained = 'N'
              and c.index_name is null
            """;

    private static final String SQL_INDEX_COUNT_BASIC = """
            select count(*)
            from all_objects o
            left join all_constraints c
              on c.owner = o.owner
             and c.index_name = o.object_name
             and c.constraint_type in ('P', 'U')
            where o.owner = ?
              and o.object_type = 'INDEX'
              and o.generated = 'N'
              and c.index_name is null
            """;

    private static final String SQL_USER_INDEX_COUNT = """
            select count(*)
            from user_objects o
            left join user_constraints c
              on c.index_name = o.object_name
             and c.constraint_type in ('P', 'U')
            where o.object_type = 'INDEX'
              and o.generated = 'N'
              and o.oracle_maintained = 'N'
              and c.index_name is null
            """;

    private static final String SQL_USER_INDEX_COUNT_BASIC = """
            select count(*)
            from user_objects o
            left join user_constraints c
              on c.index_name = o.object_name
             and c.constraint_type in ('P', 'U')
            where o.object_type = 'INDEX'
              and o.generated = 'N'
              and c.index_name is null
            """;

    private static final String SQL_INDEX_DETAIL = """
            select
                i.owner,
                i.index_name,
                i.table_name,
                i.index_type,
                i.uniqueness,
                nvl(cols.index_cols, '') as index_cols,
                nvl(i.blevel, 0) as blevel,
                nvl(i.distinct_keys, 0) as distinct_keys,
                nvl(i.leaf_blocks, 0) as leaf_blocks,
                nvl(s.bytes, 0) as size_bytes,
                nvl(i.status, 'VALID') as status
            from all_indexes i
            left join (
                select index_owner, index_name,
                       listagg(column_name, ',') within group (order by column_position) as index_cols
                from all_ind_columns
                where index_owner = ?
                  and index_name = ?
                group by index_owner, index_name
            ) cols
              on cols.index_owner = i.owner
             and cols.index_name = i.index_name
            left join (
                select segment_name, sum(bytes) as bytes
                from all_segments
                where owner = ?
                  and segment_type like 'INDEX%%'
                group by segment_name
            ) s
              on s.segment_name = i.index_name
            where i.owner = ?
              and i.index_name = ?
              and i.generated = 'N'
            """;

    private static final String SQL_INDEX_DETAIL_VIA_USER_SEGMENTS = """
            select
                i.owner,
                i.index_name,
                i.table_name,
                i.index_type,
                i.uniqueness,
                nvl(cols.index_cols, '') as index_cols,
                nvl(i.blevel, 0) as blevel,
                nvl(i.distinct_keys, 0) as distinct_keys,
                nvl(i.leaf_blocks, 0) as leaf_blocks,
                nvl(s.bytes, 0) as size_bytes,
                nvl(i.status, 'VALID') as status
            from all_indexes i
            left join (
                select index_owner, index_name,
                       listagg(column_name, ',') within group (order by column_position) as index_cols
                from all_ind_columns
                where index_owner = ?
                  and index_name = ?
                group by index_owner, index_name
            ) cols
              on cols.index_owner = i.owner
             and cols.index_name = i.index_name
            left join (
                select segment_name, sum(bytes) as bytes
                from user_segments
                where segment_type like 'INDEX%%'
                group by segment_name
            ) s
              on s.segment_name = i.index_name
            where i.owner = ?
              and i.index_name = ?
              and i.generated = 'N'
            """;

    private static final String SQL_INDEX_DETAIL_WITHOUT_SEGMENT_BYTES = """
            select
                i.owner,
                i.index_name,
                i.table_name,
                i.index_type,
                i.uniqueness,
                nvl(cols.index_cols, '') as index_cols,
                nvl(i.blevel, 0) as blevel,
                nvl(i.distinct_keys, 0) as distinct_keys,
                nvl(i.leaf_blocks, 0) as leaf_blocks,
                cast(0 as number) as size_bytes,
                nvl(i.status, 'VALID') as status
            from all_indexes i
            left join (
                select index_owner, index_name,
                       listagg(column_name, ',') within group (order by column_position) as index_cols
                from all_ind_columns
                where index_owner = ?
                  and index_name = ?
                group by index_owner, index_name
            ) cols
              on cols.index_owner = i.owner
             and cols.index_name = i.index_name
            where i.owner = ?
              and i.index_name = ?
              and i.generated = 'N'
            """;

    private static final String SQL_OBJECT_COUNT_BY_OWNER = """
            select count(*)
            from all_objects
            where owner = ?
              and object_type = ?
              and oracle_maintained = 'N'
            """;

    private static final String SQL_OBJECT_COUNT_BASIC = """
            select count(*)
            from all_objects
            where owner = ?
              and object_type = ?
            """;

    private static final String SQL_USER_OBJECT_COUNT = """
            select count(*)
            from user_objects
            where object_type = ?
              and oracle_maintained = 'N'
            """;

    private static final String SQL_USER_OBJECT_COUNT_BASIC = """
            select count(*)
            from user_objects
            where object_type = ?
            """;

    private static final String INTERNAL_SEQUENCE_PREDICATE =
            " and object_name not like 'ISEQ$$\\_%' escape '\\'\n";

    private static final String SQL_FUNCTIONS = """
            select owner, object_name
            from all_objects
            where owner = ?
              and object_type = 'FUNCTION'
            order by object_name
            """;

    private static final String SQL_PROCEDURES = """
            select owner, object_name
            from all_objects
            where owner = ?
              and object_type = 'PROCEDURE'
            order by object_name
            """;

    private static final String SQL_PACKAGES = """
            select
                p.owner,
                p.object_name as package_name,
                case when b.object_name is null then 1 else 0 end as is_empty
            from all_objects p
            left join all_objects b
              on b.owner = p.owner
             and b.object_name = p.object_name
             and b.object_type = 'PACKAGE BODY'
            where p.owner = ?
              and p.object_type = 'PACKAGE'
            order by p.object_name
            """;

    private static final String SQL_QUEUES = """
            select name, owner, queue_table
            from all_queues
            where owner = ?
              and name not like 'AQ$\\_%' escape '\\'
            order by name
            """;

    private static final String SQL_SCHEDULER_JOB_COUNT = """
            select count(*) from all_scheduler_jobs where owner = ?
            """;

    private static final String SQL_SCHEDULER_JOB_NAMES = """
            select job_name from all_scheduler_jobs where owner = ? order by job_name
            """;

    private static final String SQL_RECYCLE_BIN_COUNT = """
            select count(*) from user_recyclebin
            """;

    private static final String SQL_RECYCLE_BIN_NAMES = """
            select nvl(nullif(trim(original_name), ''), object_name) as display_name
            from user_recyclebin
            order by object_name
            """;

    private static final String SQL_INDEX_COLUMNS_FOR_TABLE = """
            select cols
            from (
                select index_name,
                       listagg(column_name, ',') within group (order by column_position) as cols
                from all_ind_columns
                where table_owner = ?
                  and table_name = ?
                group by index_name
            )
            order by 1
            """;

    @Override
    public List<User> getUsers(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.query(sqlUsers(), null, rs -> new User(rs.getString(1)));
    }

    @Override
    public List<Database> getDatabases(Connection conn) throws SQLException {
        // 兼容旧的“库列表”消费链路（如 SQL 页签下拉框）：SCHEMA 模型下把模式节点
        // 适配为 Database 视图返回；规范入口是 getMetadataDatabases（CatalogNode/Schema）。
        List<Database> databases = new ArrayList<>();
        for (CatalogNode node : getMetadataDatabases(conn)) {
            Database database = new Database(node.getName());
            database.setDbOwner(node.getDbOwner());
            database.setDbCreated(node.getDbCreated());
            database.setDbSpace(node.getDbSpace());
            database.setDbLog(node.getDbLog());
            database.setDbUseGLU(node.getDbUseGLU());
            database.setDbLocale(node.getDbLocale());
            database.setDbSize(node.getDbSize());
            databases.add(database);
        }
        return databases;
    }

    @Override
    public List<CatalogNode> getMetadataDatabases(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        SessionSchemaListContext sessionCtx = loadSessionSchemaListContext(runner);
        List<Schema> schemas;
        try {
            schemas = runner.query(sqlUsersWithSize(), null, rs -> {
                Schema db = mapSchemaDatabase(rs.getString(1));
                db.setDbSize(formatBytes(rs.getBigDecimal(2)));
                db.setDbCreated(blankToEmpty(rs.getString("created_time")));
                applySessionSchemaListContext(db, sessionCtx);
                return db;
            });
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            schemas = runner.query(sqlUsersWithCreated(), null, rs -> {
                Schema db = mapSchemaDatabase(rs.getString(1));
                db.setDbCreated(blankToEmpty(rs.getString("created_time")));
                applySessionSchemaListContext(db, sessionCtx);
                return db;
            });
        }
        String currentSchema = currentSchema(conn);
        boolean exists = schemas.stream().anyMatch(schema -> currentSchema.equalsIgnoreCase(schema.getName()));
        if (!exists) {
            schemas = new ArrayList<>(schemas);
            Schema injected = mapSchemaDatabase(currentSchema);
            String created = querySchemaCreatedTime(runner, currentSchema);
            if (created != null) {
                injected.setDbCreated(blankToEmpty(created));
            }
            applySessionSchemaListContext(injected, sessionCtx);
            schemas.add(0, injected);
        }
        return new ArrayList<>(schemas);
    }

    private record SessionSchemaListContext(String serviceName, String dbLocale) {
        static SessionSchemaListContext empty() {
            return new SessionSchemaListContext("", "");
        }
    }

    private SessionSchemaListContext loadSessionSchemaListContext(SqlRunner runner) throws SQLException {
        try {
            SessionSchemaListContext ctx = runner.queryOne(sqlSessionSchemaListContext(), null, rs ->
                    new SessionSchemaListContext(
                            blankToEmpty(rs.getString("service_name")),
                            blankToEmpty(rs.getString("db_locale"))));
            return ctx != null ? ctx : SessionSchemaListContext.empty();
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            return SessionSchemaListContext.empty();
        }
    }

    private static void applySessionSchemaListContext(CatalogNode db, SessionSchemaListContext ctx) {
        if (ctx == null) {
            return;
        }
        db.setDbUseGLU(ctx.serviceName());
        db.setDbLocale(ctx.dbLocale());
    }

    private String querySchemaCreatedTime(SqlRunner runner, String schemaName) throws SQLException {
        return runner.queryOne(
                """
                        select to_char(created, 'YYYY-MM-DD') as created_time
                        from all_users
                        where upper(username) = upper(?)
                        """,
                List.of(schemaName),
                rs -> rs.getString(1));
    }

    @Override
    public CatalogNode getDatabaseInfo(Connection conn, String databaseName) throws SQLException {
        if (databaseName == null || databaseName.isBlank()) {
            return loadCurrentDatabase(conn);
        }
        CatalogNode schema = loadSchemaInfo(conn, databaseName);
        if (schema != null) {
            return schema;
        }
        Database current = loadCurrentDatabase(conn);
        return databaseName.equalsIgnoreCase(current.getName()) ? current : null;
    }

    @Override
    public int getUserTablesCount(Connection conn) throws SQLException {
        return getUserTablesCount(conn, null);
    }

    @Override
    public int getUserTablesCount(Connection conn, String databaseName) throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return getUserTables(conn, databaseName).size();
        }
        return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName), "TABLE", null);
    }

    @Override
    public String getUserTablesSize(Connection conn, String databaseName) throws SQLException {
        return queryOwnerTableSegmentsTotalSize(conn, resolveBrowsedSchemaOwner(conn, databaseName));
    }

    @Override
    public int getSystemTablesCount(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        Integer value = runner.queryOne(sqlDictViewCount(), null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    @Override
    public String getSystemTablesSize(Connection conn, String databaseName) {
        return null;
    }

    @Override
    public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        try {
            String sql = excludesAqQueueTableArtifacts()
                    ? filterOracleMaintainedOnAllObjects(conn, sqlUserTables(), "o")
                    : filterOracleMaintained(conn, sqlUserTables(),
                    "TABLE", "t.owner", "t.table_name");
            List<Table> tables = runner.query(sql, List.of(owner), rs -> mapTable(rs, owner, false));
            return filterAqQueueTables(conn, owner, tables);
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (!isOra942ObjectNotExists(e)) {
                throw e;
            }
            String fallback = filterOracleMaintained(conn, SQL_USER_TABLES_MINIMAL_FALLBACK,
                    "TABLE", "t.owner", "t.table_name");
            return filterAqQueueTables(conn, owner,
                    runner.query(fallback, List.of(owner), rs -> mapTable(rs, owner, false)));
        }
    }

    @Override
    public List<Table> getUserTableDetails(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        boolean filterMaintained = supportsOracleMaintainedFilter(conn);
        String detailedBaseSql = "ORACLE".equalsIgnoreCase(dialectName())
                ? SQL_USER_TABLES_DETAILED_BLOCK_SIZE
                : SQL_USER_TABLES_DETAILED;
        String detailedSql = filterMaintained
                ? injectFilter(detailedBaseSql,
                " and o.oracle_maintained = 'N'")
                : detailedBaseSql;
        List<Object> detailedParams = "ORACLE".equalsIgnoreCase(dialectName())
                ? List.of(owner)
                : List.of(owner, owner);
        try {
            List<Table> tables = runner.query(detailedSql, detailedParams,
                    rs -> mapTable(rs, owner, true));
            return filterAqQueueTables(conn, owner, tables);
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (!isOra942ObjectNotExists(e)) {
                throw e;
            }
        }
        String estimateSql = filterMaintained
                ? injectFilter(SQL_USER_TABLES_DETAILED_BLOCK_SIZE,
                " and o.oracle_maintained = 'N'")
                : SQL_USER_TABLES_DETAILED_BLOCK_SIZE;
        try {
            List<Table> tables = runner.query(estimateSql, List.of(owner),
                    rs -> mapTable(rs, owner, true));
            return filterAqQueueTables(conn, owner, tables);
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (!isOra942ObjectNotExists(e)) {
                throw e;
            }
        }
        String fallback = filterOracleMaintained(conn, SQL_USER_TABLES_MINIMAL_FALLBACK,
                "TABLE", "t.owner", "t.table_name");
        return filterAqQueueTables(conn, owner,
                runner.query(fallback, List.of(owner), rs -> mapTable(rs, owner, true)));
    }

    private List<Table> filterAqQueueTables(Connection conn, String owner, List<Table> tables)
            throws SQLException {
        if (!excludesAqQueueTableArtifacts() || tables == null || tables.isEmpty()) {
            return tables == null ? List.of() : tables;
        }
        Set<String> queueTables = oracleAqQueueTableNames(conn, owner);
        return tables.stream()
                .filter(table -> table != null && table.getName() != null
                        && !queueTables.contains(table.getName().toUpperCase(Locale.ROOT)))
                .toList();
    }

    @Override
    public Table getTable(Connection conn, String databaseName, String tableName) throws SQLException {
        QualifiedObjectName objectName = parseObjectName(tableName);
        SqlRunner runner = runner(conn);
        String owner = resolveTableOwner(conn, databaseName, objectName.owner());
        boolean includeSize = canReadSchemaSegmentSize(owner);
        String tab = objectName.objectName();
        try {
            return runner.queryOne(SQL_TABLE_DETAIL, List.of(owner, owner, tab), rs -> mapTable(rs, owner, includeSize));
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (!isOra942ObjectNotExists(e)) {
                throw e;
            }
            if (owner.equalsIgnoreCase(sessionUser(conn))) {
                return runner.queryOne(SQL_TABLE_DETAIL_VIA_USER_SEGMENTS, List.of(owner, tab), rs -> mapTable(rs, owner, includeSize));
            }
            try {
                return runner.queryOne(SQL_TABLE_DETAIL_BLOCK_SIZE_ESTIMATE, List.of(owner, tab), rs -> mapTable(rs, owner, true));
            } catch (SQLException e2) {
                logger.error("Exception caught and handled by fallback (no rethrow)", e2);
                if (!isOra942ObjectNotExists(e2)) {
                    throw e2;
                }
                return runner.queryOne(SQL_TABLE_DETAIL_WITHOUT_SEGMENT_BYTES, List.of(owner, tab), rs -> mapTable(rs, owner, false));
            }
        }
    }

    @Override
    public String getTableComment(Connection conn, String tableName) throws SQLException {
        QualifiedObjectName objectName = parseObjectName(tableName);
        SqlRunner runner = runner(conn);
        String owner = resolveOwner(conn, objectName.owner());
        String comment = runner.queryOne(SQL_TABLE_COMMENT, List.of(owner, objectName.objectName()), rs -> rs.getString(1));
        return comment == null ? "" : comment;
    }

    @Override
    public ArrayList<ColumnsInfo> getColumns(Connection conn, String tableName) throws SQLException {
        QualifiedObjectName objectName = parseObjectName(tableName);
        SqlRunner runner = runner(conn);
        String owner = resolveOwner(conn, objectName.owner());
        List<ColumnsInfo> rows = runner.query(SQL_COLUMNS,
                List.of(owner, objectName.objectName(), owner, objectName.objectName()), rs -> {
            ColumnsInfo columnsInfo = new ColumnsInfo();
            // ALL_TAB_COLUMNS.DATA_DEFAULT is LONG: cannot appear in CASE/REPLACE/TO_CLOB in SQL; JDBC must read it before other columns.
            String defNorm = normalizeColumnDefault(rs.getString("default_value"));
            boolean virtualColumn = "YES".equalsIgnoreCase(rs.getString("virtual_column"));
            columnsInfo.setColDefType(virtualColumn ? "" : (defNorm.isEmpty() ? "" : "DEFAULT"));
            columnsInfo.setColDef(virtualColumn ? "" : defNorm);
            if (virtualColumn) {
                columnsInfo.setGenerationExpression(defNorm);
                columnsInfo.setGenerationStorage("VIRTUAL");
            }
            columnsInfo.setColNo(rs.getInt("column_id"));
            columnsInfo.setColName(rs.getString("column_name"));
            columnsInfo.setColType(rs.getString("data_type"));
            columnsInfo.setColLength(rs.getInt("column_length"));
            columnsInfo.setTypeP(rs.getInt("precision_value"));
            columnsInfo.setTypeS(rs.getInt("scale_value"));
            columnsInfo.setIsNullable("Y".equalsIgnoreCase(rs.getString("nullable")));
            columnsInfo.setIsPK(rs.getInt("is_pk") == 1);
            columnsInfo.setColComm(blankToEmpty(rs.getString("comments")));
            columnsInfo.setIsAutoincrement(false);
            return columnsInfo;
        });
        return new ArrayList<>(rows);
    }

    private static final int LOB_CHECK_IN_CHUNK = 500;

    private static final String SQL_COLUMNS_FOR_LOB_CHECK = """
            select
                c.data_default as default_value,
                c.table_name,
                c.column_name,
                c.data_type,
                c.virtual_column,
                case when c.char_length > 0 then c.char_length else c.data_length end as column_length
            from all_tab_cols c
            where c.owner = ?
              and c.table_name in (%s)
              and c.hidden_column = 'NO'
            order by c.table_name, c.column_id
            """;

    @Override
    public Map<String, List<ColumnsInfo>> getColumnsForLobCheck(
            Connection conn, String databaseName, List<String> tableNames) throws SQLException {
        if (tableNames == null || tableNames.isEmpty()) {
            return Map.of();
        }
        try {
            Map<String, List<ColumnsInfo>> columnsByUpperTable = new LinkedHashMap<>();
            Map<String, List<String>> tablesByOwner = new LinkedHashMap<>();
            for (String tableName : tableNames) {
                if (tableName == null || tableName.isBlank()) {
                    continue;
                }
                QualifiedObjectName objectName = parseObjectName(tableName);
                String owner = resolveOwner(conn, objectName.owner());
                String upper = objectName.objectName().toUpperCase(Locale.ROOT);
                columnsByUpperTable.computeIfAbsent(upper, k -> new ArrayList<>());
                tablesByOwner.computeIfAbsent(owner, k -> new ArrayList<>()).add(upper);
            }
            SqlRunner runner = runner(conn);
            for (Map.Entry<String, List<String>> entry : tablesByOwner.entrySet()) {
                List<String> tables = entry.getValue();
                for (int start = 0; start < tables.size(); start += LOB_CHECK_IN_CHUNK) {
                    List<String> chunk = tables.subList(start, Math.min(start + LOB_CHECK_IN_CHUNK, tables.size()));
                    String placeholders = String.join(",", java.util.Collections.nCopies(chunk.size(), "?"));
                    List<Object> params = new ArrayList<>(chunk.size() + 1);
                    params.add(entry.getKey());
                    params.addAll(chunk);
                    runner.query(SQL_COLUMNS_FOR_LOB_CHECK.formatted(placeholders), params, rs -> {
                        // DATA_DEFAULT 是 LONG，须先于其它列读取（同 getColumns）
                        String defNorm = normalizeColumnDefault(rs.getString("default_value"));
                        ColumnsInfo columnsInfo = new ColumnsInfo();
                        if ("YES".equalsIgnoreCase(rs.getString("virtual_column"))) {
                            columnsInfo.setGenerationExpression(defNorm);
                            columnsInfo.setGenerationStorage("VIRTUAL");
                        }
                        columnsInfo.setColName(rs.getString("column_name"));
                        columnsInfo.setColType(rs.getString("data_type"));
                        columnsInfo.setColLength(rs.getInt("column_length"));
                        String table = rs.getString("table_name").trim().toUpperCase(Locale.ROOT);
                        List<ColumnsInfo> list = columnsByUpperTable.get(table);
                        if (list != null) {
                            list.add(columnsInfo);
                        }
                        return columnsInfo;
                    });
                }
            }
            Map<String, List<ColumnsInfo>> result = new LinkedHashMap<>();
            for (String tableName : tableNames) {
                if (tableName == null) {
                    continue;
                }
                String bare = MetadataRepository.unqualifiedTableName(tableName);
                result.put(tableName,
                        columnsByUpperTable.getOrDefault(bare.toUpperCase(Locale.ROOT), List.of()));
            }
            return result;
        } catch (SQLException e) {
            logger.warn("Batch LOB column query failed, fallback to per-table getColumns", e);
            return MetadataRepository.super.getColumnsForLobCheck(conn, databaseName, tableNames);
        }
    }

    @Override
    public List<TableConstraint> getTableConstraints(Connection conn, String tableName)
            throws SQLException {
        if (conn == null || tableName == null || tableName.isBlank()) {
            return List.of();
        }
        QualifiedObjectName objectName = parseObjectName(tableName);
        String owner = resolveOwner(conn, objectName.owner());
        Map<String, List<String>> columns = new LinkedHashMap<>();
        SqlRunner runner = runner(conn);
        runner.query(SQL_TABLE_UNIQUE_CONSTRAINTS, List.of(owner, objectName.objectName()), rs -> {
            String name = rs.getString("constraint_name");
            String column = rs.getString("column_name");
            if (name != null && column != null && !column.isBlank()) {
                columns.computeIfAbsent(name, ignored -> new ArrayList<>()).add(column.trim());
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
        runner.query(SQL_TABLE_CHECK_CONSTRAINTS, List.of(owner, objectName.objectName()), rs -> {
            // LONG 列必须先读取，之后再访问同一行的其他列。
            String condition = rs.getString("search_condition");
            String name = rs.getString("constraint_name");
            if (name != null && condition != null && !condition.isBlank()) {
                result.add(new TableConstraint(name, List.of(),
                        "CHECK (" + condition.trim() + ")"));
            }
            return null;
        });
        return result;
    }

    /**
     * Oracle JDBC 的 getExportedKeys 在部分驱动/owner 组合下返回空；迁移直接读数据字典，
     * 并保留列顺序、宿主表、引用表和删除规则。
     */
    @Override
    public List<ForeignKey> getTableForeignKeys(Connection conn, String tableName) throws SQLException {
        QualifiedObjectName objectName = parseObjectName(tableName);
        String owner = resolveOwner(conn, objectName.owner());
        if (isCurrentUserSchema(conn, owner)) {
            return readForeignKeys(conn, SQL_USER_FOREIGN_KEYS_BY_TABLE,
                    List.of(objectName.objectName()));
        }
        return readForeignKeys(conn, SQL_FOREIGN_KEYS_BY_TABLE,
                List.of(owner, objectName.objectName()));
    }

    /** 迁移对象列表/数量使用同一条数据字典查询，避免“显示为 0、实际存在外键”。 */
    @Override
    public List<ForeignKey> getForeignKeys(Connection conn, String databaseName) throws SQLException {
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        return readForeignKeys(conn, filterOracleMaintained(conn, SQL_FOREIGN_KEYS_BY_OWNER, "TABLE", "c.owner", "c.table_name"), List.of(owner));
    }

    @Override
    public List<MetadataObjectRef> getForeignKeyReferences(Connection conn, String databaseName)
            throws SQLException {
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        return foreignKeyReferences(
                conn,
                owner,
                supportsOracleMaintainedFilter(conn),
                isCurrentUserSchema(conn, owner));
    }

    private List<ForeignKey> readForeignKeys(Connection conn, String sql, List<Object> params)
            throws SQLException {
        List<ForeignKeyRow> rows = runner(conn).query(sql, params, rs -> new ForeignKeyRow(
                rs.getString("constraint_name"),
                rs.getString("table_name"),
                rs.getString("ref_table_name"),
                rs.getString("column_name"),
                rs.getString("ref_column_name"),
                rs.getInt("position"),
                rs.getString("delete_rule")));
        LinkedHashMap<String, ForeignKey> byName = new LinkedHashMap<>();
        Map<String, List<ForeignKeyRow>> rowsByName = new LinkedHashMap<>();
        for (ForeignKeyRow row : rows) {
            String name = row.name();
            if (name == null || name.isBlank()) {
                continue;
            }
            byName.computeIfAbsent(name, ignored -> {
                ForeignKey foreignKey = new ForeignKey(name);
                foreignKey.setTableName(row.tableName());
                foreignKey.setRefTableName(row.refTableName());
                foreignKey.setDeleteRule(foreignKeyRule(row.deleteRule()));
                return foreignKey;
            });
            rowsByName.computeIfAbsent(name, ignored -> new ArrayList<>()).add(row);
        }
        for (Map.Entry<String, ForeignKey> entry : byName.entrySet()) {
            List<ForeignKeyRow> columns = rowsByName.getOrDefault(entry.getKey(), List.of());
            columns.sort(java.util.Comparator.comparingInt(ForeignKeyRow::position));
            entry.getValue().setColumns(String.join(", ",
                    columns.stream().map(ForeignKeyRow::columnName).toList()));
            entry.getValue().setRefColumns(String.join(", ",
                    columns.stream().map(ForeignKeyRow::refColumnName).toList()));
        }
        return new ArrayList<>(byName.values());
    }

    private static String foreignKeyRule(String rule) {
        if (rule == null || rule.isBlank() || "NO ACTION".equalsIgnoreCase(rule.trim())) {
            return null;
        }
        return rule.trim();
    }

    private record ForeignKeyRow(String name, String tableName, String refTableName,
                                 String columnName, String refColumnName,
                                 int position, String deleteRule) {
    }

    @Override
    public List<Index> getIndexes(Connection conn, String databaseName) throws SQLException {
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        if (excludesAqQueueTableArtifacts()) {
            return oracleIndexRows(conn, owner).stream()
                    .map(row -> mapOracleIndexRow(row, owner))
                    .toList();
        }
        SqlRunner runner = runner(conn);
        // 索引列表不查询段大小，避免 dba/all_segments 查询拖慢列表加载
        String sql = filterOracleMaintained(conn, sqlIndexes(),
                "INDEX", "i.owner", "i.index_name");
        return runner.query(sql, List.of(owner, owner),
                rs -> mapIndex(rs, owner, false));
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn,
                                                        String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        if (kind == MetadataObjectKind.SYSTEM_TABLE) {
            return runner(conn).query(SQL_SYSTEM_TABLE_REFERENCES, null,
                    rs -> new MetadataObjectRef(rs.getString(1), "view"));
        }
        boolean filterOracleMaintained = supportsOracleMaintainedFilter(conn);
        boolean currentUserSchema = isCurrentUserSchema(conn, owner);
        return switch (kind) {
            case SYSTEM_TABLE -> throw new IllegalStateException("handled above");
            case TABLE -> excludesAqQueueTableArtifacts()
                    ? getUserTables(conn, databaseName).stream()
                    .map(Table::getName)
                    .filter(name -> name != null && !name.isBlank())
                    .map(MetadataObjectRef::new)
                    .toList()
                    : objectReferences(conn, owner, "TABLE",
                    filterOracleMaintained, currentUserSchema);
            case VIEW -> excludesAqQueueTableArtifacts()
                    ? getViews(conn, databaseName).stream()
                    .map(View::getName)
                    .filter(name -> name != null && !name.isBlank())
                    .map(MetadataObjectRef::new)
                    .toList()
                    : objectReferences(conn, owner, "VIEW",
                    filterOracleMaintained, currentUserSchema);
            case SEQUENCE -> excludesAqQueueTableArtifacts()
                    ? getSequences(conn, databaseName).stream()
                    .map(Sequence::getName)
                    .filter(name -> name != null && !name.isBlank())
                    .map(MetadataObjectRef::new)
                    .toList()
                    : sequenceReferences(conn, owner,
                    filterOracleMaintained, currentUserSchema);
            case SYNONYM -> excludesAqQueueTableArtifacts()
                    ? getSynonyms(conn, databaseName).stream()
                    .map(Synonym::getName)
                    .filter(name -> name != null && !name.isBlank())
                    .map(MetadataObjectRef::new)
                    .toList()
                    : objectReferences(conn, owner, "SYNONYM",
                    filterOracleMaintained, currentUserSchema);
            case TRIGGER -> excludesAqQueueTableArtifacts()
                    ? getTriggers(conn, databaseName).stream()
                    .filter(trigger -> trigger != null
                            && trigger.getName() != null && !trigger.getName().isBlank())
                    .map(trigger -> new MetadataObjectRef(
                            trigger.getName(), blankToEmpty(trigger.getTableName())))
                    .toList()
                    : triggerReferences(conn, owner,
                    filterOracleMaintained, currentUserSchema);
            case FUNCTION -> excludesAqQueueTableArtifacts()
                    ? getFunctions(conn, databaseName, false).stream()
                    .map(Function::getName)
                    .filter(name -> name != null && !name.isBlank())
                    .map(MetadataObjectRef::new)
                    .toList()
                    : objectReferences(conn, owner, "FUNCTION",
                    filterOracleMaintained, currentUserSchema);
            case PROCEDURE -> excludesAqQueueTableArtifacts()
                    ? getProcedures(conn, databaseName, false).stream()
                    .map(Procedure::getName)
                    .filter(name -> name != null && !name.isBlank())
                    .map(MetadataObjectRef::new)
                    .toList()
                    : objectReferences(conn, owner, "PROCEDURE",
                    filterOracleMaintained, currentUserSchema);
            case PACKAGE -> excludesAqQueueTableArtifacts()
                    ? getPackages(conn, databaseName).stream()
                    .map(DBPackage::getName)
                    .filter(name -> name != null && !name.isBlank())
                    .map(MetadataObjectRef::new)
                    .toList()
                    : objectReferences(conn, owner, "PACKAGE",
                    filterOracleMaintained, currentUserSchema);
            case TYPE -> excludesAqQueueTableArtifacts()
                    ? getObjectTypes(conn, databaseName).stream()
                    .map(Type::getName)
                    .filter(name -> name != null && !name.isBlank())
                    .map(MetadataObjectRef::new)
                    .toList()
                    : objectReferences(conn, owner, "TYPE",
                    filterOracleMaintained, currentUserSchema);
            case QUEUE -> queueReferences(conn, databaseName);
            case INDEX -> indexReferences(conn, owner,
                    filterOracleMaintained, currentUserSchema);
            case FOREIGN_KEY -> foreignKeyReferences(conn, owner,
                    filterOracleMaintained, currentUserSchema);
            case JOB -> getSchedulerJobNames(conn, databaseName).stream()
                    .map(MetadataObjectRef::new).toList();
            case RECYCLE_BIN -> getRecycleBinDisplayNames(conn).stream()
                    .map(MetadataObjectRef::new).toList();
            default -> MetadataRepository.super.getObjectReferences(
                    conn, databaseName, kind);
        };
    }

    private List<MetadataObjectRef> objectReferences(Connection conn, String owner,
                                                      String objectType,
                                                      boolean filterOracleMaintained,
                                                      boolean currentUserSchema) throws SQLException {
        String sql;
        List<Object> parameters;
        if (currentUserSchema) {
            sql = filterOracleMaintained
                    ? SQL_USER_OBJECT_REFERENCES
                    : SQL_USER_OBJECT_REFERENCES_BASIC;
            parameters = List.of(objectType);
        } else {
            sql = filterOracleMaintained
                    ? SQL_OBJECT_REFERENCES_BY_OWNER
                    : SQL_OBJECT_REFERENCES_BASIC;
            parameters = List.of(owner, objectType);
        }
        if ("TABLE".equals(objectType)) {
            sql = currentUserSchema
                    ? excludeAqQueueTables(sql, "USER", "user_objects.object_name")
                    : excludeAqQueueTables(sql, "all_objects.owner", "all_objects.object_name");
        } else if ("VIEW".equals(objectType)) {
            sql = currentUserSchema
                    ? excludeAqQueueTableViews(sql, "user_objects.object_name")
                    : excludeAqQueueTableViews(sql, "all_objects.object_name");
        }
        return runner(conn).query(sql, parameters,
                rs -> new MetadataObjectRef(rs.getString(1)));
    }

    private List<MetadataObjectRef> sequenceReferences(Connection conn, String owner,
                                                        boolean filterOracleMaintained,
                                                        boolean currentUserSchema)
            throws SQLException {
        String sql;
        List<Object> parameters;
        if (currentUserSchema) {
            sql = filterOracleMaintained
                    ? SQL_USER_SEQUENCE_REFERENCES
                    : SQL_USER_SEQUENCE_REFERENCES_BASIC;
            parameters = null;
        } else {
            sql = filterOracleMaintained
                    ? SQL_SEQUENCE_REFERENCES_BY_OWNER
                    : SQL_SEQUENCE_REFERENCES_BASIC;
            parameters = List.of(owner);
        }
        return runner(conn).query(sql, parameters,
                rs -> new MetadataObjectRef(rs.getString(1)));
    }

    private List<MetadataObjectRef> triggerReferences(Connection conn, String owner,
                                                       boolean filterOracleMaintained,
                                                       boolean currentUserSchema)
            throws SQLException {
        String sql;
        List<Object> parameters;
        if (currentUserSchema && filterOracleMaintained) {
            sql = SQL_USER_TRIGGER_REFERENCES;
            parameters = null;
        } else {
            sql = filterOracleMaintained
                    ? SQL_TRIGGER_REFERENCES_BY_OWNER
                    : SQL_TRIGGER_REFERENCES_BASIC;
            parameters = List.of(owner);
        }
        return runner(conn).query(sql, parameters,
                rs -> new MetadataObjectRef(
                        rs.getString("trigger_name"),
                        rs.getString("table_name") == null
                                ? "" : rs.getString("table_name").trim()));
    }

    private List<MetadataObjectRef> indexReferences(Connection conn, String owner,
                                                     boolean filterOracleMaintained,
                                                     boolean currentUserSchema)
            throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return oracleIndexRows(conn, owner).stream()
                    .map(row -> new MetadataObjectRef(row.indexName(), row.tableName()))
                    .toList();
        }
        String sql;
        List<Object> parameters;
        if (currentUserSchema && filterOracleMaintained) {
            sql = SQL_USER_INDEX_REFERENCES;
            parameters = null;
        } else {
            sql = filterOracleMaintained
                    ? SQL_INDEX_REFERENCES_BY_OWNER
                    : SQL_INDEX_REFERENCES_BY_OWNER_BASIC;
            parameters = List.of(owner);
        }
        return runner(conn).query(sql, parameters,
                rs -> new MetadataObjectRef(
                        rs.getString("index_name"),
                        rs.getString("table_name") == null
                                ? "" : rs.getString("table_name").trim()));
    }

    private List<OracleIndexRow> oracleIndexRows(Connection conn, String owner) throws SQLException {
        SqlRunner runner = runner(conn);
        String sql = filterOracleMaintainedOnAllObjects(conn, sqlIndexes(), "o");
        List<OracleIndexRow> rows = runner.query(sql, List.of(owner, owner),
                rs -> new OracleIndexRow(
                        rs.getString("index_name"),
                        blankToEmpty(rs.getString("table_name")),
                        blankToEmpty(rs.getString("index_type")),
                        blankToEmpty(rs.getString("uniqueness")),
                        blankToFallback(rs.getString("status"), "VALID")));
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<String> queueTables = oracleAqQueueTableNames(conn, owner);
        List<OracleIndexRow> result = new ArrayList<>(rows.size());
        for (OracleIndexRow row : rows) {
            if (row.indexName() == null || row.indexName().isBlank()
                    || queueTables.contains(row.tableName().toUpperCase(Locale.ROOT))) {
                continue;
            }
            result.add(row);
        }
        return result;
    }

    private Set<String> oracleAqQueueTableNames(Connection conn, String owner) throws SQLException {
        SqlRunner runner = runner(conn);
        Set<String> queueTables = new HashSet<>();
        for (OracleAqArtifact artifact : runner.query(SQL_ORACLE_AQ_ARTIFACTS, List.of(owner, owner),
                rs -> new OracleAqArtifact(
                        blankToEmpty(rs.getString("object_name")),
                        rs.getInt("artifact_kind")))) {
            String queueTable = artifact.artifactKind() == 0
                    ? artifact.objectName()
                    : queueTableFromAqView(artifact.objectName());
            if (!queueTable.isBlank()) {
                queueTables.add(queueTable.toUpperCase(Locale.ROOT));
            }
        }
        return queueTables;
    }

    private static String queueTableFromAqView(String viewName) {
        String value = viewName == null ? "" : viewName.trim();
        String upper = value.toUpperCase(Locale.ROOT);
        if (upper.startsWith("AQ$_") && upper.endsWith("_F")) {
            return value.substring(4, Math.max(4, value.length() - 2));
        }
        if (upper.startsWith("AQ$")) {
            return value.substring(3);
        }
        return "";
    }

    private static Index mapOracleIndexRow(OracleIndexRow row, String owner) {
        Index index = new Index(row.indexName());
        index.setDatabase(owner);
        index.setIndexOwner(owner);
        index.setTableOwner(owner);
        index.setTabname(row.tableName());
        index.setCols("");
        index.setIdxtype(row.indexType());
        index.setUnique("UNIQUE".equalsIgnoreCase(row.uniqueness()));
        index.setLevels("0");
        index.setUniqvalues("0");
        index.setPagesize("");
        index.setTotalpages("0");
        index.setTotalsize("");
        index.setIsdisabled(!"VALID".equalsIgnoreCase(row.status()));
        return index;
    }

    private record OracleIndexRow(String indexName, String tableName, String indexType,
                                  String uniqueness, String status) {
    }

    private record OracleAqArtifact(String objectName, int artifactKind) {
    }

    private List<MetadataObjectRef> foreignKeyReferences(Connection conn, String owner,
                                                          boolean filterOracleMaintained,
                                                          boolean currentUserSchema)
            throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            String sql = filterOracleMaintained
                    ? SQL_FOREIGN_KEY_REFERENCES_BY_OWNER_FILTERED
                    : SQL_FOREIGN_KEY_REFERENCES_BY_OWNER;
            return runner(conn).query(sql, List.of(owner),
                    rs -> new MetadataObjectRef(
                            rs.getString("constraint_name"),
                            blankToEmpty(rs.getString("table_name"))));
        }
        String sql;
        List<Object> parameters;
        if (currentUserSchema) {
            sql = filterOracleMaintained
                    ? SQL_USER_FOREIGN_KEY_REFERENCES_FILTERED
                    : SQL_USER_FOREIGN_KEY_REFERENCES;
            parameters = null;
        } else {
            sql = filterOracleMaintained
                    ? SQL_FOREIGN_KEY_REFERENCES_BY_OWNER_FILTERED
                    : SQL_FOREIGN_KEY_REFERENCES_BY_OWNER;
            parameters = List.of(owner);
        }
        return runner(conn).query(sql, parameters,
                rs -> new MetadataObjectRef(
                        rs.getString("constraint_name"),
                        rs.getString("table_name") == null
                                ? "" : rs.getString("table_name").trim()));
    }

    private int countObjectReferences(Connection conn, String owner,
                                      String objectType,
                                      String additionalPredicate) throws SQLException {
        boolean filterOracleMaintained = supportsOracleMaintainedFilter(conn);
        boolean currentUserSchema = isCurrentUserSchema(conn, owner);
        String sql;
        List<Object> parameters;
        if (currentUserSchema) {
            sql = filterOracleMaintained
                    ? SQL_USER_OBJECT_COUNT
                    : SQL_USER_OBJECT_COUNT_BASIC;
            parameters = List.of(objectType);
        } else {
            sql = filterOracleMaintained
                    ? SQL_OBJECT_COUNT_BY_OWNER
                    : SQL_OBJECT_COUNT_BASIC;
            parameters = List.of(owner, objectType);
        }
        if ("TABLE".equals(objectType)) {
            sql = currentUserSchema
                    ? excludeAqQueueTables(sql, "USER", "user_objects.object_name")
                    : excludeAqQueueTables(sql, "all_objects.owner", "all_objects.object_name");
        } else if ("VIEW".equals(objectType)) {
            sql = currentUserSchema
                    ? excludeAqQueueTableViews(sql, "user_objects.object_name")
                    : excludeAqQueueTableViews(sql, "all_objects.object_name");
        }
        if (additionalPredicate != null && !additionalPredicate.isBlank()) {
            sql = sql + additionalPredicate + "\n";
        }
        Integer value = runner(conn).queryOne(sql, parameters, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    @Override
    public List<Index> getTableIndexes(Connection conn, String databaseName, String tableName)
            throws SQLException {
        QualifiedObjectName objectName = parseObjectName(tableName);
        String owner = resolveTableOwner(conn, databaseName, objectName.owner());
        String table = objectName.objectName();
        return runner(conn).query(SQL_TABLE_INDEXES,
                List.of(owner, table, owner, table), rs -> mapIndex(rs, owner, false));
    }

    @Override
    public int getIndexCount(Connection conn) throws SQLException {
        return getIndexCount(conn, null);
    }

    @Override
    public int getIndexCount(Connection conn, String databaseName) throws SQLException {
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        boolean filterOracleMaintained = supportsOracleMaintainedFilter(conn);
        boolean currentUserSchema = isCurrentUserSchema(conn, owner);
        return indexReferences(conn, owner, filterOracleMaintained, currentUserSchema).size();
    }

    @Override
    public String getIndexSize(Connection conn) throws SQLException {
        return null;
    }

    @Override
    public Index getIndex(Connection conn, String databaseName, String indexName) throws SQLException {
        QualifiedObjectName objectName = parseObjectName(indexName);
        SqlRunner runner = runner(conn);
        String owner = resolveOwner(conn, objectName.owner());
        boolean includeSize = canReadSchemaSegmentSize(owner);
        String idx = objectName.objectName();
        try {
            return runner.queryOne(SQL_INDEX_DETAIL, List.of(owner, idx, owner, owner, idx), rs -> mapIndex(rs, owner, includeSize));
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (!isOra942ObjectNotExists(e)) {
                throw e;
            }
            if (owner.equalsIgnoreCase(sessionUser(conn))) {
                return runner.queryOne(SQL_INDEX_DETAIL_VIA_USER_SEGMENTS, List.of(owner, idx, owner, idx), rs -> mapIndex(rs, owner, includeSize));
            }
            return runner.queryOne(SQL_INDEX_DETAIL_WITHOUT_SEGMENT_BYTES, List.of(owner, idx, owner, idx), rs -> mapIndex(rs, owner, false));
        }
    }

    @Override
    public int getSequenceCount(Connection conn) throws SQLException {
        return getSequenceCount(conn, null);
    }

    @Override
    public int getSequenceCount(Connection conn, String databaseName) throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return getSequences(conn, databaseName).size();
        }
        return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName),
                "SEQUENCE", INTERNAL_SEQUENCE_PREDICATE);
    }

    @Override
    public List<Sequence> getSequences(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        String sql = excludesAqQueueTableArtifacts()
                ? filterOracleMaintainedOnAllObjects(conn, sqlSequences(), "o")
                : filterOracleMaintained(conn, sqlSequences(),
                "SEQUENCE", "s.sequence_owner", "s.sequence_name");
        return runner.query(sql, List.of(owner), rs -> mapSequence(rs, owner));
    }

    @Override
    public int getSynonymCount(Connection conn) throws SQLException {
        return getSynonymCount(conn, null);
    }

    @Override
    public int getSynonymCount(Connection conn, String databaseName) throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return getSynonyms(conn, databaseName).size();
        }
        return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName),
                "SYNONYM", null);
    }

    @Override
    public List<Synonym> getSynonyms(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        String sql = excludesAqQueueTableArtifacts()
                ? filterOracleMaintainedOnAllObjects(conn, sqlSynonyms(), "o")
                : filterOracleMaintained(conn, sqlSynonyms(),
                "SYNONYM", "s.owner", "s.synonym_name");
        return runner.query(sql, List.of(owner), rs -> mapSynonym(rs, owner));
    }

    @Override
    public int getTriggerCount(Connection conn) throws SQLException {
        return getTriggerCount(conn, null);
    }

    @Override
    public int getTriggerCount(Connection conn, String databaseName) throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return getTriggers(conn, databaseName).size();
        }
        return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName),
                "TRIGGER", null);
    }

    @Override
    public List<Trigger> getTriggers(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        String sql = excludesAqQueueTableArtifacts()
                ? filterOracleMaintainedOnAllObjects(conn, sqlTriggers(), "o")
                : filterOracleMaintained(conn, sqlTriggers(),
                "TRIGGER", "t.owner", "t.trigger_name");
        return runner.query(sql, List.of(owner), rs -> mapTrigger(rs, owner));
    }

    @Override
    public List<Trigger> getTableTriggers(Connection conn, String databaseName, String tableName) throws SQLException {
        if (tableName == null || tableName.isBlank()) return getTriggers(conn, databaseName);
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        String base = injectFilter(sqlTriggers(), " and UPPER(t.table_name) = UPPER(?)");
        String sql = excludesAqQueueTableArtifacts()
                ? filterOracleMaintainedOnAllObjects(conn, base, "o")
                : filterOracleMaintained(conn, base, "TRIGGER", "t.owner", "t.trigger_name");
        return runner.query(sql, List.of(owner, tableName), rs -> mapTrigger(rs, owner));
    }

    @Override
    public Trigger getTrigger(Connection conn, String databaseName, String triggerName) throws SQLException {
        QualifiedObjectName objectName = parseObjectName(triggerName);
        SqlRunner runner = runner(conn);
        String owner = resolveOwner(conn, objectName.owner());
        return runner.queryOne(sqlTriggerDetail(), List.of(owner, objectName.objectName()), rs -> mapTrigger(rs, owner));
    }

    @Override
    public int getViewCount(Connection conn) throws SQLException {
        return getViewCount(conn, null);
    }

    @Override
    public int getViewCount(Connection conn, String databaseName) throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return getViews(conn, databaseName).size();
        }
        return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName),
                "VIEW", null);
    }

    @Override
    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        String sql = excludesAqQueueTableArtifacts()
                ? filterOracleMaintainedOnAllObjects(conn, sqlViews(), "o")
                : filterOracleMaintained(conn, sqlViews(), "VIEW", "v.owner", "v.view_name");
        sql = excludeAqQueueTableViews(sql, "v.view_name");
        List<View> views = runner.query(sql, List.of(owner), rs -> {
            View view = new View(rs.getString("view_name"));
            view.setDbname(owner);
            view.setOwner(rs.getString("owner"));
            view.setCreateTime(blankToEmpty(rs.getString("created_time")));
            view.setFlags(FLAGS);
            return view;
        });
        if (!excludesAqQueueTableArtifacts()) {
            return views;
        }
        return views.stream()
                .filter(view -> view != null && !isAqQueueViewName(view.getName()))
                .toList();
    }

    @Override
    public int getSystemDualTabId(Connection conn) {
        return 0;
    }

    @Override
    public boolean hasSysProcTypeColumn(Connection conn) {
        return false;
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        return getFunctionCount(conn, filterType, null);
    }

    @Override
    public int getFunctionCount(Connection conn, boolean filterType, String databaseName)
            throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return getFunctions(conn, databaseName, filterType).size();
        }
        return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName),
                "FUNCTION", null);
    }

    @Override
    public List<Function> getFunctions(Connection conn, String databaseName, boolean filterType) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        return runner.query(filterOracleMaintainedOnAllObjects(conn, SQL_FUNCTIONS, "all_objects"), List.of(owner), rs -> {
            Function function = new Function(rs.getString("object_name"));
            function.setDatabase(owner);
            function.setOwner(rs.getString("owner"));
            function.setRows(0);
            return function;
        });
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType) throws SQLException {
        return getProcedureCount(conn, filterType, null);
    }

    @Override
    public int getProcedureCount(Connection conn, boolean filterType, String databaseName)
            throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return getProcedures(conn, databaseName, filterType).size();
        }
        return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName),
                "PROCEDURE", null);
    }

    @Override
    public List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        return runner.query(filterOracleMaintainedOnAllObjects(conn, SQL_PROCEDURES, "all_objects"), List.of(owner), rs -> {
            Procedure procedure = new Procedure(rs.getString("object_name"));
            procedure.setDatabase(owner);
            procedure.setOwner(rs.getString("owner"));
            procedure.setRows(0);
            procedure.setProcFlags(PROC_FLAGS);
            return procedure;
        });
    }

    @Override
    public int getPackageCount(Connection conn) throws SQLException {
        return getPackageCount(conn, null);
    }

    @Override
    public int getPackageCount(Connection conn, String databaseName) throws SQLException {
        if (excludesAqQueueTableArtifacts()) {
            return getPackages(conn, databaseName).size();
        }
        return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName),
                "PACKAGE", null);
    }

    @Override
    public List<DBPackage> getPackages(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        return runner.query(filterOracleMaintainedOnAllObjects(conn, SQL_PACKAGES, "p"), List.of(owner), rs -> {
            DBPackage dbPackage = new DBPackage(rs.getString("package_name"));
            dbPackage.setDatabase(owner);
            dbPackage.setOwner(rs.getString("owner"));
            dbPackage.setRows(0);
            dbPackage.setIsEmpty(rs.getInt("is_empty") == 1);
            return dbPackage;
        });
    }

    @Override
    public int getObjectTypeCount(Connection conn, String databaseName) throws SQLException {
        try {
            if (excludesAqQueueTableArtifacts()) {
                return getObjectTypes(conn, databaseName).size();
            }
            return countObjectReferences(conn, resolveBrowsedSchemaOwner(conn, databaseName),
                    "TYPE", null);
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (isOra942ObjectNotExists(e)) {
                return 0;
            }
            throw e;
        }
    }

    @Override
    public List<Type> getObjectTypes(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        try {
            String sql = excludesAqQueueTableArtifacts()
                    ? filterOracleMaintainedOnAllObjects(conn, sqlTypes(), "o")
                    : filterOracleMaintained(conn, sqlTypes(),
                    "TYPE", "all_types.owner", "all_types.type_name");
            return runner.query(sql, List.of(owner), rs -> {
                Type row = new Type(rs.getString("type_name"));
                row.setDatabase(owner);
                row.setOwner(rs.getString("owner"));
                row.setTypeKind(blankToEmpty(rs.getString("typecode")));
                return row;
            });
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (isOra942ObjectNotExists(e)) {
                return List.of();
            }
            throw e;
        }
    }

    @Override
    public int getQueueCount(Connection conn, String databaseName) throws SQLException {
        return getQueues(conn, databaseName).size();
    }

    private List<MetadataObjectRef> queueReferences(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        try {
            return runner.query(filterOracleMaintained(conn, SQL_QUEUES, "QUEUE",
                            "all_queues.owner", "all_queues.name"), List.of(owner),
                    rs -> new MetadataObjectRef(
                            blankToEmpty(rs.getString("name")),
                            blankToEmpty(rs.getString("queue_table"))));
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (isOra942ObjectNotExists(e)) {
                return List.of();
            }
            throw e;
        }
    }

    @Override
    public List<Queue> getQueues(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        try {
            return runner.query(filterOracleMaintained(conn, SQL_QUEUES, "QUEUE",
                    "all_queues.owner", "all_queues.name"), List.of(owner), rs -> {
                Queue row = new Queue(rs.getString("name"));
                row.setDatabase(owner);
                row.setOwner(rs.getString("owner"));
                return row;
            });
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (isOra942ObjectNotExists(e)) {
                return List.of();
            }
            throw e;
        }
    }

    @Override
    public int getSchedulerJobCount(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        try {
            Integer value = runner.queryOne(SQL_SCHEDULER_JOB_COUNT, List.of(owner), rs -> rs.getInt(1));
            return value == null ? 0 : value;
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (isOra942ObjectNotExists(e)) {
                return 0;
            }
            throw e;
        }
    }

    @Override
    public List<String> getSchedulerJobNames(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = runner(conn);
        String owner = resolveBrowsedSchemaOwner(conn, databaseName);
        try {
            return runner.query(SQL_SCHEDULER_JOB_NAMES, List.of(owner), rs -> blankToEmpty(rs.getString(1)));
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (isOra942ObjectNotExists(e)) {
                return List.of();
            }
            throw e;
        }
    }

    @Override
    public int getRecycleBinCount(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        try {
            Integer value = runner.queryOne(SQL_RECYCLE_BIN_COUNT, null, rs -> rs.getInt(1));
            return value == null ? 0 : value;
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (isOra942ObjectNotExists(e)) {
                return 0;
            }
            throw e;
        }
    }

    @Override
    public List<String> getRecycleBinDisplayNames(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        try {
            return runner.query(SQL_RECYCLE_BIN_NAMES, null, rs -> blankToEmpty(rs.getString(1)));
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            if (isOra942ObjectNotExists(e)) {
                return List.of();
            }
            throw e;
        }
    }

    @Override
    public List<String> getStorageSpacesForCreateDatabase(Connection conn) {
        return List.of();
    }

    @Override
    public void changeDatabase(Connection conn, String databaseName) throws SQLException {
        applyCurrentSchema(conn, databaseName);
    }

    @Override
    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        applyCurrentSchema(conn, databaseName);
    }

    @Override
    public List<String> getIndexColumnsForTable(Connection conn, String tableName) throws SQLException {
        QualifiedObjectName objectName = parseObjectName(tableName);
        SqlRunner runner = runner(conn);
        String owner = resolveOwner(conn, objectName.owner());
        return runner.query(SQL_INDEX_COLUMNS_FOR_TABLE, List.of(owner, objectName.objectName()), rs -> rs.getString(1));
    }

    protected SqlRunner runner(Connection conn) {
        return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
    }

    private Database loadCurrentDatabase(Connection conn) throws SQLException {
        String fallbackName = fallbackDatabaseName(conn);
        String fallbackOwner = currentSchema(conn);
        SqlRunner runner = runner(conn);
        Database database = runner.queryOne(sqlCurrentDatabase(), null, rs -> {
            Database row = new Database(blankToFallback(rs.getString("dbname"), fallbackName));
            row.setDbOwner(blankToFallback(rs.getString("owner"), fallbackOwner));
            row.setDbCreated(blankToEmpty(rs.getString("created_time")));
            row.setDbSpace(blankToEmpty(rs.getString("dbspace")));
            row.setDbLog("");
            row.setDbUseGLU(blankToEmpty(rs.getString("service_name")));
            row.setDbLocale(blankToEmpty(rs.getString("db_locale")));
            row.setDbSize(formatBytes(rs.getBigDecimal("schema_bytes")));
            return row;
        });
        if (database != null) {
            return database;
        }
        Database fallback = new Database(fallbackName);
        fallback.setDbOwner(fallbackOwner);
        fallback.setDbCreated("");
        fallback.setDbSpace("");
        fallback.setDbLog("");
        fallback.setDbUseGLU("");
        fallback.setDbLocale("");
        fallback.setDbSize(ZERO_SIZE);
        return fallback;
    }

    private static final String SQL_SCHEMA_SIZE = """
            select nvl(sum(bytes), 0) from dba_segments where owner = ?
            """;

    private Schema loadSchemaInfo(Connection conn, String schemaName) throws SQLException {
        SqlRunner runner = runner(conn);
        return runner.queryOne(sqlSchemaInfo(), List.of(schemaName), rs -> {
            Schema schema = new Schema(blankToFallback(rs.getString("schema_name"), schemaName));
            schema.setDbOwner(blankToFallback(rs.getString("schema_name"), schemaName));
            schema.setDbCreated(blankToEmpty(rs.getString("created_time")));
            schema.setDbSpace("");
            schema.setDbLog("");
            schema.setDbUseGLU(blankToEmpty(rs.getString("service_name")));
            schema.setDbLocale(blankToEmpty(rs.getString("db_locale")));
            schema.setDbSize(querySchemaSize(conn, schema.getName()));
            return schema;
        });
    }

    private String querySchemaSize(Connection conn, String schemaName) {
        try {
            return queryFormattedSize(conn, SQL_SCHEMA_SIZE, List.of(schemaName));
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            try {
                if (schemaName.equalsIgnoreCase(sessionUser(conn))) {
                    return queryFormattedSize(conn, SQL_USER_TABLES_SIZE, null);
                }
            } catch (SQLException ignored) {
                logger.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            return "";
        }
    }

    private String sessionUser(Connection conn) throws SQLException {
        SqlRunner runner = runner(conn);
        String sessionUser = runner.queryOne(SQL_SESSION_USER, null, rs -> rs.getString(1));
        return blankToFallback(sessionUser, dialectName());
    }

    /**
     * USER_* dictionary views avoid the cross-schema privilege branches in ALL_* views.
     * They only describe the login user, regardless of CURRENT_SCHEMA.
     */
    private boolean isCurrentUserSchema(Connection conn, String owner) {
        if (!"ORACLE".equalsIgnoreCase(dialectName()) || owner == null || owner.isBlank()) {
            return false;
        }
        try {
            String userName = conn.getMetaData().getUserName();
            return userName != null && owner.equalsIgnoreCase(userName.trim());
        } catch (SQLException ignored) {
            logger.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            return false;
        }
    }

    /**
     * {@code user_segments} reflects the login user, not {@code CURRENT_SCHEMA}. List/detail SQL uses
     * {@code all_segments} with owner so sizes can load for any schema the session can see.
     */
    private static boolean canReadSchemaSegmentSize(String schemaName) {
        return schemaName != null && !schemaName.isBlank();
    }

    private String queryOwnerTableSegmentsTotalSize(Connection conn, String owner) throws SQLException {
        if (owner == null || owner.isBlank()) {
            return null;
        }
        String userTableSizeSql = excludeAqQueueTables(
                SQL_USER_TABLES_SIZE, "USER", "s.segment_name");
        String dbaTableSizeSql = excludeAqQueueTables(
                SQL_DBA_TABLE_SEGMENTS_SUM_BY_OWNER, "s.owner", "s.segment_name");
        String allTableSizeSql = excludeAqQueueTables(
                SQL_ALL_TABLE_SEGMENTS_SUM_BY_OWNER, "s.owner", "s.segment_name");
        if (isCurrentUserSchema(conn, owner)) {
            try {
                return queryFormattedSize(conn, userTableSizeSql, null);
            } catch (SQLException ignored) {
                logger.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
                // Fall back to the cross-schema views below.
            }
        }
        try {
            return queryFormattedSize(conn, dbaTableSizeSql, List.of(owner));
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            try {
                return queryFormattedSize(conn, allTableSizeSql, List.of(owner));
            } catch (SQLException e2) {
                logger.error("Exception caught and handled by fallback (no rethrow)", e2);
                if (owner.equalsIgnoreCase(sessionUser(conn))) {
                    return queryFormattedSize(conn, userTableSizeSql, null);
                }
                return null;
            }
        }
    }

    private String queryOwnerIndexSegmentsTotalSize(Connection conn, String owner) throws SQLException {
        if (owner == null || owner.isBlank()) {
            return null;
        }
        try {
            return queryFormattedSize(conn, SQL_DBA_INDEX_SEGMENTS_SUM_BY_OWNER, List.of(owner));
        } catch (SQLException e) {
            logger.error("Exception caught and handled by fallback (no rethrow)", e);
            try {
                return queryFormattedSize(conn, SQL_ALL_INDEX_SEGMENTS_SUM_BY_OWNER, List.of(owner));
            } catch (SQLException e2) {
                logger.error("Exception caught and handled by fallback (no rethrow)", e2);
                if (owner.equalsIgnoreCase(sessionUser(conn))) {
                    return queryFormattedSize(conn, SQL_INDEX_SIZE, null);
                }
                return null;
            }
        }
    }

    private String fallbackDatabaseName(Connection conn) {
        try {
            String catalog = conn.getCatalog();
            if (catalog != null && !catalog.isBlank()) {
                return catalog;
            }
        } catch (Exception ignored) {
            logger.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        try {
            String schema = conn.getSchema();
            if (schema != null && !schema.isBlank()) {
                return schema;
            }
        } catch (Exception ignored) {
            logger.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
        }
        return dialectName();
    }

    protected String resolveOwner(Connection conn, String owner) throws SQLException {
        return owner == null || owner.isBlank() ? currentSchema(conn) : owner;
    }

    /** Schema / database node in the tree (e.g. other user's schema); avoids relying on JDBC {@code getSchema()} alone. */
    private String resolveBrowsedSchemaOwner(Connection conn, String databaseName) throws SQLException {
        if (databaseName != null && !databaseName.isBlank()) {
            return databaseName.trim();
        }
        return currentSchema(conn);
    }

    private String resolveTableOwner(Connection conn, String databaseName, String ownerFromQualifier) throws SQLException {
        if (ownerFromQualifier != null && !ownerFromQualifier.isBlank()) {
            return ownerFromQualifier;
        }
        return resolveBrowsedSchemaOwner(conn, databaseName);
    }

    private String queryFormattedSize(Connection conn, String sql, List<Object> params) throws SQLException {
        SqlRunner runner = runner(conn);
        BigDecimal value = runner.queryOne(sql, params, rs -> rs.getBigDecimal(1));
        return formatBytes(value);
    }

    private Schema mapSchemaDatabase(String schemaName) {
        Schema schema = new Schema(blankToFallback(schemaName, dialectName()));
        schema.setDbOwner(schema.getName());
        schema.setDbCreated("");
        schema.setDbSpace("");
        schema.setDbLog("");
        schema.setDbUseGLU("");
        schema.setDbLocale("");
        schema.setDbSize("");
        return schema;
    }

    private void applyTableLoggingType(Table table, java.sql.ResultSet rs) throws SQLException {
        String log = rs.getString("logging");
        if (log != null && "NO".equalsIgnoreCase(log.trim())) {
            table.setTableTypeCode("nologging");
        } else {
            table.setTableTypeCode("logging");
        }
    }

    private Table mapTable(java.sql.ResultSet rs, String databaseName, boolean includeSize) throws SQLException {
        Table table = new Table(rs.getString("table_name"));
        table.setTableCatalog(databaseName);
        table.setTableOwner(rs.getString("owner"));
        table.setCreateTime(blankToEmpty(rs.getString("created_time")));
        table.setTableComm(blankToEmpty(rs.getString("table_comment")));
        applyTableLoggingType(table, rs);
        table.setLockType("");
        table.setIsfragment(0);
        table.setExtents(0);
        table.setNrows(rs.getInt("num_rows"));
        table.setPagesize(0);
        table.setNptotal(rs.getInt("blocks"));
        table.setTotalsize(includeSize ? formatBytes(rs.getBigDecimal("size_bytes")) : "");
        table.setNpdata(rs.getInt("blocks"));
        table.setUsedsize(includeSize ? formatBytes(rs.getBigDecimal("size_bytes")) : "");
        return table;
    }

    private Index mapIndex(java.sql.ResultSet rs, String databaseName, boolean includeSize) throws SQLException {
        Index index = new Index(rs.getString("index_name"));
        index.setDatabase(databaseName);
        index.setIndexOwner(rs.getString("owner"));
        index.setTableOwner(rs.getString("owner"));
        index.setTabname(rs.getString("table_name"));
        index.setCols(blankToEmpty(rs.getString("index_cols")));
        index.setIdxtype(blankToEmpty(rs.getString("index_type")));
        index.setUnique("UNIQUE".equalsIgnoreCase(rs.getString("uniqueness")));
        index.setLevels(String.valueOf(rs.getInt("blevel")));
        index.setUniqvalues(String.valueOf(rs.getLong("distinct_keys")));
        index.setPagesize("");
        index.setTotalpages(String.valueOf(rs.getLong("leaf_blocks")));
        index.setTotalsize(includeSize ? formatBytes(rs.getBigDecimal("size_bytes")) : "");
        index.setIsdisabled(!"VALID".equalsIgnoreCase(rs.getString("status")));
        return index;
    }

    private Sequence mapSequence(java.sql.ResultSet rs, String databaseName) throws SQLException {
        Sequence sequence = new Sequence(rs.getString("sequence_name"));
        sequence.setDatabase(databaseName);
        sequence.setSeqOwner(rs.getString("sequence_owner"));
        sequence.setMinVal(safeToLong(toBigInteger(rs.getBigDecimal("min_value"))));
        sequence.setMaxVal(safeToLong(toBigInteger(rs.getBigDecimal("max_value"))));
        sequence.setIncVal(safeToLong(toBigInteger(rs.getBigDecimal("increment_by"))));
        sequence.setCache(safeToLong(toBigInteger(rs.getBigDecimal("cache_size"))));
        sequence.setNextVal(toBigInteger(rs.getBigDecimal("last_number")));
        sequence.setIsCycle(blankToEmpty(rs.getString("cycle_flag")));
        sequence.setIsOrder(blankToEmpty(rs.getString("order_flag")));
        sequence.setCreated(blankToEmpty(rs.getString("created_time")));
        sequence.setFlags(FLAGS);
        return sequence;
    }

    private Synonym mapSynonym(java.sql.ResultSet rs, String databaseName) throws SQLException {
        Synonym synonym = new Synonym(rs.getString("synonym_name"));
        synonym.setDatabase(databaseName);
        synonym.setSynonymType("PRIVATE");
        synonym.setSynOwner(rs.getString("owner"));
        synonym.setROwner(blankToEmpty(rs.getString("table_owner")));
        synonym.setRTabName(blankToEmpty(rs.getString("table_name")));
        synonym.setRServerName(blankToEmpty(rs.getString("db_link")));
        synonym.setCreated(blankToEmpty(rs.getString("created_time")));
        synonym.setFlags(FLAGS);
        return synonym;
    }

    private Trigger mapTrigger(java.sql.ResultSet rs, String databaseName) throws SQLException {
        Trigger trigger = new Trigger(rs.getString("trigger_name"));
        trigger.setDatabase(databaseName);
        trigger.setTableName(blankToEmpty(rs.getString("table_name")));
        trigger.setTriggerType(blankToEmpty(rs.getString("trigger_type")));
        trigger.setIsdisabled(!"ENABLED".equalsIgnoreCase(rs.getString("status")));
        trigger.setTriggerMode("O");
        return trigger;
    }

    private String formatBytes(BigDecimal value) {
        if (value == null || value.signum() <= 0) {
            return ZERO_SIZE;
        }
        double bytes = value.doubleValue();
        String[] units = {"B", "KB", "MB", "GB", "TB", "PB"};
        int unitIndex = 0;
        while (bytes >= 1024 && unitIndex < units.length - 1) {
            bytes /= 1024.0;
            unitIndex++;
        }
        if (unitIndex == 0) {
            return value.toBigInteger().toString() + units[unitIndex];
        }
        if (bytes >= 100) {
            return String.format(Locale.ROOT, "%.0f%s", bytes, units[unitIndex]);
        }
        if (bytes >= 10) {
            return String.format(Locale.ROOT, "%.1f%s", bytes, units[unitIndex]);
        }
        return String.format(Locale.ROOT, "%.2f%s", bytes, units[unitIndex]);
    }

    private BigInteger toBigInteger(BigDecimal value) {
        return value == null ? BigInteger.ZERO : value.toBigInteger();
    }

    private long safeToLong(BigInteger value) {
        if (value == null) {
            return 0L;
        }
        if (value.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
            return Long.MAX_VALUE;
        }
        if (value.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) < 0) {
            return Long.MIN_VALUE;
        }
        return value.longValue();
    }

    /** Whitespace cleanup previously done in SQL; kept for LONG defaults read via JDBC. */
    private static String normalizeColumnDefault(String raw) {
        if (raw == null) {
            return "";
        }
        String t = raw.replace("\r", " ").replace("\n", " ").trim();
        return t.isEmpty() ? "" : t;
    }

    protected String blankToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    protected String blankToFallback(String value, String fallback) {
        String normalized = blankToEmpty(value);
        return normalized.isEmpty() ? fallback : normalized;
    }

    protected QualifiedObjectName parseObjectName(String rawName) {
        if (rawName == null) {
            return new QualifiedObjectName("", "");
        }
        boolean inQuotes = false;
        int splitIndex = -1;
        for (int i = 0; i < rawName.length(); i++) {
            char current = rawName.charAt(i);
            if (current == '"') {
                inQuotes = !inQuotes;
            } else if (current == '.' && !inQuotes) {
                splitIndex = i;
            }
        }
        if (splitIndex < 0) {
            return new QualifiedObjectName("", normalizeIdentifier(rawName));
        }
        String owner = normalizeIdentifier(rawName.substring(0, splitIndex));
        String objectName = normalizeIdentifier(rawName.substring(splitIndex + 1));
        return new QualifiedObjectName(owner, objectName);
    }

    /**
     * 归一化为字典存储形式：去掉包围引号/反引号；未加引号的标识符按 Oracle 规则转大写，
     * 加引号的保持原样（大小写敏感）。字典查询用 {@code =} 精确匹配，避免 {@code upper()} 全扫。
     */
    private String normalizeIdentifier(String identifier) {
        if (identifier == null) {
            return "";
        }
        String normalized = identifier.trim();
        boolean quoted = false;
        if (normalized.length() >= 2 && normalized.startsWith("\"") && normalized.endsWith("\"")) {
            normalized = normalized.substring(1, normalized.length() - 1);
            quoted = true;
        } else if (normalized.length() >= 2 && normalized.startsWith("`") && normalized.endsWith("`")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        normalized = normalized.trim();
        return quoted ? normalized : normalized.toUpperCase(Locale.ROOT);
    }

    protected record QualifiedObjectName(String owner, String objectName) {
    }
}
