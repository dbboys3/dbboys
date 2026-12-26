package com.dbboys.dialect.common;

import com.dbboys.core.MetadataRepository;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.infra.db.SqlRunner;
import com.dbboys.infra.util.SqlParserUtil;
import com.dbboys.model.*;

import java.math.BigInteger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


/**
 * Shared metadata implementation for the Informix family of dialects (Informix, GBase 8s).
 * Dialect differences are isolated behind the hook methods below; everything else is verbatim shared.
 */
public abstract class InformixFamilyMetadataRepository implements MetadataRepository {
    private static final Logger log = LogManager.getLogger(InformixFamilyMetadataRepository.class);
    protected static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 300;

    // ------------------------------------------------------------------
    // Dialect hooks
    // ------------------------------------------------------------------

    /** Built-in system owner name ({@code "gbasedbt"} / {@code "informix"}); used in system-catalog SQL and user checks. */
    protected abstract String systemOwnerName();

    /** First-character expression for an index-name column: {@code LEFT(col,1)} (GBase) or {@code col[1,1]} (Informix). */
    protected abstract String idxFirstChar(String column);

    /** Table-comment query; empty string means table comments are unsupported (always returns {@code ""}). */
    protected abstract String sqlTableComment();

    /** Extra statement run after {@code database ?} in {@link #setDatabase} (e.g. GBase sqlmode); {@code null} = none. */
    protected String postSetDatabaseStatement() {
        return null;
    }

    private static final String SQL_DATABASES_DEFAULT = """
            select t1.*,t2.allocedsize from(
            SELECT trim(name) dbname,
            trim(owner) owner,
            to_char(created,'YYYY-MM-DD')  created_time,
            TRIM(DBINFO('dbspace',partnum)) AS dbspace,
            CASE WHEN is_logging+is_buff_log=1 THEN 'unbuffered'
                 WHEN is_logging+is_buff_log=2 THEN 'buffered'
                 WHEN is_logging+is_buff_log=0 THEN 'nolog'
            ELSE '' END Logging_mode,
            is_nls,
            trim(replace(replace(dbs_collate,'57372','UTF8'),'5488','GB18030-2000'))
            FROM sysmaster:sysdatabases d,sysmaster:sysdbslocale s where d.name=s.dbs_dbsname
            order by
            case when name in ('sysmaster','sysuser','sysadmin','sysutils','sysha','syscdr','syscdcv1','%s','sys')
            then 0 else 1 end,name
            ) t1
            left join
            (
            SELECT
            trim(st.dbsname) dbname,
            format_units(sum(sin.ti_nptotal*sd.pagesize),'b') allocedsize
            from
            sysmaster:systabnames st JOIN sysmaster:systabinfo sin ON  st.partnum=sin.ti_partnum
            JOIN sysmaster:sysdbspaces sd ON sd.dbsnum = trunc(st.partnum/1048576)
            GROUP BY 1
            )t2
            on t1.dbname=t2.dbname
            """;

    private static final String SQL_DATABASES_FALLBACK = """
            select t1.*,t2.allocedsize from(
            SELECT trim(name) dbname,
            trim(owner) owner,
            to_char(created,'YYYY-MM-DD')  created_time,
            TRIM(DBINFO('dbspace',partnum)) AS dbspace,
            CASE WHEN is_logging+is_buff_log=1 THEN 'unbuffered'
                 WHEN is_logging+is_buff_log=2 THEN 'buffered'
                 WHEN is_logging+is_buff_log=0 THEN 'nolog'
            ELSE '' END Logging_mode,
            is_nls,
            trim(replace(replace(dbs_collate,'57372','UTF8'),'5488','GB18030-2000'))
            FROM sysmaster.sysdatabases d,sysmaster.sysdbslocale s where d.name=s.dbs_dbsname
            order by
            case when name in ('sysmaster','sysuser','sysadmin','sysutils','sysha','syscdr','syscdcv1','%s','sys')
            then 0 else 1 end,name
            ) t1
            left join
            (
            SELECT
            trim(st.dbsname) dbname,
            format_units(sum(sin.ti_nptotal*sd.pagesize),'b') allocedsize
            from
            sysmaster.systabnames st JOIN sysmaster.systabinfo sin ON  st.partnum=sin.ti_partnum
            JOIN sysmaster.sysdbspaces sd ON sd.dbsnum = trunc(st.partnum/1048576)
            GROUP BY 1
            )t2
            on t1.dbname=t2.dbname
            """;

    private static final String SQL_DATABASE_INFO = """
            select t1.*,t2.allocedsize from(
            SELECT trim(name) dbname,
            trim(owner) owner,
            to_char(created,'YYYY-MM-DD')  created_time,
            TRIM(DBINFO('dbspace',partnum)) AS dbspace,
            CASE WHEN is_logging+is_buff_log=1 THEN 'unbuffered'
                 WHEN is_logging+is_buff_log=2 THEN 'buffered'
                 WHEN is_logging+is_buff_log=0 THEN 'nolog'
            ELSE '' END Logging_mode,
            is_nls,
            trim(replace(replace(dbs_collate,'57372','UTF8'),'5488','GB18030-2000'))
            FROM sysmaster:sysdatabases d,sysmaster:sysdbslocale s where d.name=s.dbs_dbsname
            and trim(name)  =?
            ) t1
            left join
            (
            SELECT
            trim(st.dbsname) dbname,
            format_units(sum(sin.ti_nptotal*sin.ti_pagesize),'b') allocedsize
            from
            sysmaster:systabnames st JOIN sysmaster:systabinfo sin ON  st.partnum=sin.ti_partnum
            where st.dbsname=?
            GROUP BY 1
            )t2
            on t1.dbname=t2.dbname
            """;

    private static final String SQL_USERS = """
            select trim(username) username from sysuser:sysusermap where username!='public';
            """;

    private static final String SQL_DBSPACE_FOR_CREATE_DATABASE = """
            SELECT name,pgsize,
            CASE when extendablechunks >0 THEN 'autoextendable' ELSE free_size||'GB Free' END AS freesize

            from(
            SELECT trim(B.name) as name,
            CASE  WHEN (sysmaster:bitval(B.flags,'0x10')>0 AND sysmaster:bitval(B.flags,'0x2')>0)
              THEN 'MirroredBlobspace'
              WHEN sysmaster:bitval(B.flags,'0x10')>0  THEN 'Blobspace'
              WHEN sysmaster:bitval(B.flags,'0x2000')>0 AND sysmaster:bitval(B.flags,'0x8000')>0
              THEN 'TempSbspace'
              WHEN sysmaster:bitval(B.flags,'0x2000')>0 THEN 'TempDbspace'
              WHEN (sysmaster:bitval(B.flags,'0x8000')>0 AND sysmaster:bitval(B.flags,'0x2')>0)
              THEN 'MirroredSbspace'
              WHEN sysmaster:bitval(B.flags,'0x8000')>0  THEN 'SmartBlobspace'
              WHEN sysmaster:bitval(B.flags,'0x2')>0    THEN 'MirroredDbspace'
                    ELSE   'Dbspace'
            END  as dbstype,
             round(sum(decode(mdsize,-1,nfree,udfree))*2/1024/1024,2) as free_size,
              TRUNC(MAX(A.pagesize/1024))||"K Page," as pgsize,
              sum(is_extendable) extendablechunks
            FROM sysmaster:syschunks A, sysmaster:sysdbstab B
            WHERE A.dbsnum = B.dbsnum
             GROUP BY name, 2
            ORDER BY extendablechunks DESC,free_size DESC)
            WHERE dbstype='Dbspace'
            """;

    private static final String SQL_USER_TABLES_COUNT = """
            select count(*) from systables where tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION')  and tabtype in ('T','E')
            """;

    private static final String SQL_USER_TABLES_SIZE = """
            select format_units(sum(i.ti_nptotal*i.ti_pagesize),'b')
            from systables s
            left join (
                select trim(tabname) tabname, partnum
                from sysmaster:systabnames
                where dbsname = ?
            ) n on trim(s.tabname) = n.tabname
            left join sysmaster:systabinfo i on i.ti_partnum = n.partnum
            where s.tabid > (SELECT tabid FROM systables WHERE tabname = ' VERSION')
              and s.tabtype in ('T','E')
            """;

    private static final String SQL_SYSTEM_TABLES_COUNT = """
            select count(*) from systables where tabid<=(SELECT tabid FROM systables WHERE tabname = ' VERSION')
            """;

    private static final String SQL_SYSTEM_TABLES_SIZE = """
            select format_units(sum(i.ti_nptotal*i.ti_pagesize),'b')
            from systables s
            left join (
                select trim(tabname) tabname, partnum
                from sysmaster:systabnames
                where dbsname = ?
            ) n on trim(s.tabname) = n.tabname
            left join sysmaster:systabinfo i on i.ti_partnum = n.partnum
            where s.tabid <= (SELECT tabid FROM systables WHERE tabname = ' VERSION')
            """;

    private static final String SQL_TABLE_FOLDER_SIZES = """
            select format_units(sum(case when s.tabtype in ('T','E') and s.tabid > (
                        SELECT tabid FROM systables WHERE tabname = ' VERSION'
                    ) then i.ti_nptotal * i.ti_pagesize else 0 end),'b') user_size,
                   format_units(sum(case when s.tabid <= (
                        SELECT tabid FROM systables WHERE tabname = ' VERSION'
                    ) then i.ti_nptotal * i.ti_pagesize else 0 end),'b') system_size
            from systables s
            left join (
                select trim(tabname) tabname, partnum
                from sysmaster:systabnames
                where dbsname = ?
            ) n on trim(s.tabname) = n.tabname
            left join sysmaster:systabinfo i on i.ti_partnum = n.partnum
            """;

    private static final String SQL_SYSTEM_TABLES = """
            select %s,dt.tabname,max(dt.owner),max(to_char(dt.created,'YYYY-MM-DD')),max(case when dt.tabtype=='V' then 'view' else 'table' end ),max(dt.locklevel) lock_level,
            max(case when dt.partnum==0 then 1 else 0 end) isfragment,sum(ti_nextns) extents,
            sum(sin.ti_nrows) nrows,max(sin.ti_pagesize) pagesize, sum(sin.ti_nptotal) nptotal, nvl(format_units(sum(sin.ti_nptotal*sin.ti_pagesize),'b') ,'0.000B')  total_size,
            sum(sin.ti_npdata) npused,nvl(format_units(sum(sin.ti_npdata*sin.ti_pagesize),'b'),'0.000B') used_size
            from systables dt left join sysmaster:systabnames st
            on trim(dt.tabname)=trim(st.tabname) and st.dbsname=?
            left join sysmaster:systabinfo sin on st.partnum=sin.ti_partnum
            where  dt.tabid<=(SELECT tabid FROM systables WHERE tabname = ' VERSION')
            group by 1,2
            order by  2
            """;

    private static final String SQL_USER_TABLES = """
            select %s,tabname,max(owner),max(createtime),max(tabtype),max(locklevel),max(isfragment),
            sum(ti_nextns) extents,
            sum(ti_nrows) nrows,max(ti_pagesize) pagesize, sum(ti_nptotal) nptotal,  format_units(sum(ti_nptotal*ti_pagesize),'b')  total_size,
            sum(ti_npdata) npused,format_units(sum(ti_npdata*ti_pagesize),'b')
             from
            (select tabname,owner,to_char(created,'YYYY-MM-DD') createtime,
            case when bitand(t.flags,16)=16 then 'raw' when bitand(t.flags,32)=32 then 'external' else 'standard' end tabtype,
            locklevel,case when t.partnum==0 then 1 else 0 end isfragment,
            case when t.partnum=0 then f.partn else t.partnum end  as partnum
            from
            systables t left join sysfragments f on t.tabid=f.tabid and f.fragtype='T' 
            where t.tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION') and tabtype in ('T','E')
            ) t
            left join sysmaster:systabinfo i on i.ti_partnum=partnum
            group by 1,2
            order by  2
            """;

    private static final String SQL_TABLE_DETAIL = """
            select %s,max(tabname),max(owner),max(createtime),max(tabtype),max(locklevel),max(isfragment),
            sum(ti_nextns) extents,
            sum(ti_nrows) nrows,max(ti_pagesize) pagesize, sum(ti_nptotal) nptotal,  format_units(sum(ti_nptotal*ti_pagesize),'b')  total_size,
            sum(ti_npdata) npused,format_units(sum(ti_npdata*ti_pagesize),'b')
             from
            (select tabname,owner,to_char(created,'YYYY-MM-DD') createtime,
            case when bitand(t.flags,16)=16 then 'raw' when bitand(t.flags,32)=32 then 'external' else 'standard' end tabtype,
            locklevel,case when t.partnum==0 then 1 else 0 end isfragment,
            case when t.partnum=0 then f.partn else t.partnum end  as partnum
            from
            systables t left join sysfragments f on t.tabid=f.tabid and f.fragtype='T' 
            where tabname=?) t
            join sysmaster:systabinfo i on i.ti_partnum=partnum
            """;

    private static final String SQL_INDEXES = """
            select %1$s, case when instr(i.idxname,'$$') > 0 then substr(i.idxname, instr(i.idxname,'$$')+2) else i.idxname end, t.tabname,
            trim( case when i.part1 > 0 then( select colname from syscolumns where colno = i.part1 and tabid = i.tabid ) else '' end )
            || trim( case when i.part2 > 0 then( select ',' || colname from syscolumns where colno = i.part2 and tabid = i.tabid ) else '' end )
            || trim( case when i.part3 > 0 then( select ',' || colname from syscolumns where colno = i.part3 and tabid = i.tabid ) else '' end )
            || trim( case when i.part4 > 0 then( select ',' || colname from syscolumns where colno = i.part4 and tabid = i.tabid ) else '' end )
            || trim( case when i.part5 > 0 then( select ',' || colname from syscolumns where colno = i.part5 and tabid = i.tabid ) else '' end )
            || trim( case when i.part6 > 0 then( select ',' || colname from syscolumns where colno = i.part6 and tabid = i.tabid ) else '' end )
            || trim( case when i.part7 > 0 then( select ',' || colname from syscolumns where colno = i.part7 and tabid = i.tabid ) else '' end )
            || trim( case when i.part8 > 0 then( select ',' || colname from syscolumns where colno = i.part8 and tabid = i.tabid ) else '' end )
            || trim( case when i.part9 > 0 then( select ',' || colname from syscolumns where colno = i.part9 and tabid = i.tabid ) else '' end )
            || trim( case when i.part10 > 0 then( select ',' || colname from syscolumns where colno = i.part10 and tabid = i.tabid ) else '' end )
            || trim( case when i.part11 > 0 then( select ',' || colname from syscolumns where colno = i.part11 and tabid = i.tabid ) else '' end )
            || trim( case when i.part12 > 0 then( select ',' || colname from syscolumns where colno = i.part12 and tabid = i.tabid ) else '' end )
            || trim( case when i.part13 > 0 then( select ',' || colname from syscolumns where colno = i.part13 and tabid = i.tabid ) else '' end )
            || trim( case when i.part14 > 0 then( select ',' || colname from syscolumns where colno = i.part14 and tabid = i.tabid ) else '' end )
            || trim( case when i.part15 > 0 then( select ',' || colname from syscolumns where colno = i.part15 and tabid = i.tabid ) else '' end )
            || trim( case when i.part16 > 0 then( select ',' || colname from syscolumns where colno = i.part16 and tabid = i.tabid ) else '' end ) as cols,
            i.idxtype,
            i.levels,
            i.nunique,
            sin.ti_pagesize pagesize,
            sum(sin.ti_nptotal) nptotal,
            format_units(sum(sin.ti_nptotal*sin.ti_pagesize),'b')  total_size,
            max(o.state),
            i.idxname raw_idxname
            from
            systables t join sysindexes i
            on t.tabid = i.tabid and t.tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION') and %2$s != ' '
            join sysobjstate o on  o.tabid=t.tabid and o.name=i.idxname
            left join sysmaster:systabnames st
            on trim(i.idxname)=trim(st.tabname) and st.dbsname=?
            left join sysmaster:systabinfo sin on st.partnum=sin.ti_partnum
            group by 1,2,3,4,5,6,7,8,12
            order by 3,4
            """;

    private static final String SQL_INDEX_COUNT = """
            select count(*) from sysindexes i,systables t where i.tabid=t.tabid and t.tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION') and %s != ' '
            """;

    private static final String SQL_INDEX_SIZE = """
            select format_units(sum(ti_nptotal*ti_pagesize),'b')
            from sysindexes s left join sysmaster:systabnames n on trim(s.idxname)=trim(n.tabname)
            left join sysmaster:systabinfo i on i.ti_partnum=n.partnum
            where s.tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION') and %s != ' '
            """;

    private static final String SQL_INDEX_SIZE_BY_DATABASE = """
            select format_units(sum(i.ti_nptotal*i.ti_pagesize),'b')
            from sysindexes s
            left join (
                select trim(tabname) tabname, partnum
                from sysmaster:systabnames
                where dbsname = ?
            ) n on trim(s.idxname) = n.tabname
            left join sysmaster:systabinfo i on i.ti_partnum = n.partnum
            where s.tabid > (SELECT tabid FROM systables WHERE tabname = ' VERSION')
              and %s != ' '
            """;

    private static final String SQL_INDEX = """
            select %1$s, i.idxname, t.tabname,
            trim( case when i.part1 > 0 then( select colname from syscolumns where colno = i.part1 and tabid = i.tabid ) else '' end )
            || trim( case when i.part2 > 0 then( select ',' || colname from syscolumns where colno = i.part2 and tabid = i.tabid ) else '' end )
            || trim( case when i.part3 > 0 then( select ',' || colname from syscolumns where colno = i.part3 and tabid = i.tabid ) else '' end )
            || trim( case when i.part4 > 0 then( select ',' || colname from syscolumns where colno = i.part4 and tabid = i.tabid ) else '' end )
            || trim( case when i.part5 > 0 then( select ',' || colname from syscolumns where colno = i.part5 and tabid = i.tabid ) else '' end )
            || trim( case when i.part6 > 0 then( select ',' || colname from syscolumns where colno = i.part6 and tabid = i.tabid ) else '' end )
            || trim( case when i.part7 > 0 then( select ',' || colname from syscolumns where colno = i.part7 and tabid = i.tabid ) else '' end )
            || trim( case when i.part8 > 0 then( select ',' || colname from syscolumns where colno = i.part8 and tabid = i.tabid ) else '' end )
            || trim( case when i.part9 > 0 then( select ',' || colname from syscolumns where colno = i.part9 and tabid = i.tabid ) else '' end )
            || trim( case when i.part10 > 0 then( select ',' || colname from syscolumns where colno = i.part10 and tabid = i.tabid ) else '' end )
            || trim( case when i.part11 > 0 then( select ',' || colname from syscolumns where colno = i.part11 and tabid = i.tabid ) else '' end )
            || trim( case when i.part12 > 0 then( select ',' || colname from syscolumns where colno = i.part12 and tabid = i.tabid ) else '' end )
            || trim( case when i.part13 > 0 then( select ',' || colname from syscolumns where colno = i.part13 and tabid = i.tabid ) else '' end )
            || trim( case when i.part14 > 0 then( select ',' || colname from syscolumns where colno = i.part14 and tabid = i.tabid ) else '' end )
            || trim( case when i.part15 > 0 then( select ',' || colname from syscolumns where colno = i.part15 and tabid = i.tabid ) else '' end )
            || trim( case when i.part16 > 0 then( select ',' || colname from syscolumns where colno = i.part16 and tabid = i.tabid ) else '' end ) as cols,
            i.idxtype,
            i.levels,
            i.nunique,
            sin.ti_pagesize pagesize,
            sum(sin.ti_nptotal) nptotal,
            format_units(sum(sin.ti_nptotal*sin.ti_pagesize),'b')  total_size,
            max(o.state)
            from
            systables t join sysindexes i
            on t.tabid = i.tabid and i.idxname==? and %2$s != ' '
            join sysobjstate o on  o.tabid=t.tabid and o.name=i.idxname
            left join sysmaster:systabnames st
            on trim(i.idxname)=trim(st.tabname)
            left join sysmaster:systabinfo sin on st.partnum=sin.ti_partnum
            group by 1,2,3,4,5,6,7,8
            order by 3,4
            """;

    private static final String SQL_SEQUENCE_COUNT = """
            select count(*) from systables where tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION') and tabtype in('Q')
            """;

    private static final String SQL_SEQUENCES = """
            select %s,tabname as seqname,min_val,max_val,inc_val,cache,cur_serial8,t.created
            from systables t,syssequences q,sysmaster:sysptnhdr p
            where t.tabtype='Q' and t.tabid=q.tabid and t.partnum=p.partnum
            """;

    private static final String SQL_SYNONYM_COUNT = """
            select count(*) from systables where tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION') and tabtype in('P','S')
            """;

    private static final String SQL_SYNONYMS = """
            select %s,tabname,case tabtype when 'S' then 'PUBLIC' else 'PRIVATE' end,created
            from systables where tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION') and tabtype in ('P','S')
            """;

    private static final String SQL_TRIGGER_COUNT = """
            select count(*) from systriggers
            """;

    private static final String SQL_TRIGGERS = """
            select %s,tabname,trigname,
            case event when 'S' then 'select' when 'D' then 'delete' when 'U' then 'update' when 'I' then 'insert' end,
            s.state
            from systriggers t,sysobjstate s,systables st
            where t.tabid=st.tabid and s.objtype='T' and s.name=t.trigname
            """;

    private static final String SQL_TRIGGER = """
            select %s,tabname,trigname,
            case event when 'S' then 'select' when 'D' then 'delete' when 'U' then 'update' when 'I' then 'insert' end,
            s.state
            from systriggers t,sysobjstate s,systables st
            where t.tabid=st.tabid and s.objtype='T' and s.name=t.trigname and t.trigname=?
            """;

    private static final String SQL_VIEW_COUNT = """
            select count(*) from systables where tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION')  and tabtype='V'
            """;

    private static final String SQL_VIEWS = """
            select %s,tabname,owner,to_char(created,'YYYY-MM-DD')
            from systables where tabid>(SELECT tabid FROM systables WHERE tabname = ' VERSION')  and tabtype='V'
            """;

    private static final String SQL_SYS_DUAL_TABID = """
            select tabid from systables where tabname='dual'
            """;

    private static final String SQL_SYS_PROC_HAS_TYPE = """
            select count(*) from systables t,syscolumns c where t.tabid=c.tabid and t.tabname='sysprocedures' and c.colname='type'
            """;

    private static final String SQL_FUNCTION_COUNT = """
            SELECT COUNT(distinct procname) FROM sysprocedures WHERE isproc = 'f' and mode='O'%s
            """;

    private static final String SQL_FUNCTIONS = """
            select distinct %1$s,procname,owner FROM sysprocedures WHERE isproc = 'f' and mode='O'%2$s
            """;

    private static final String SQL_PROCEDURE_COUNT = """
            SELECT COUNT(distinct procname ) FROM sysprocedures WHERE isproc = 't' and mode='O'%s
            """;

    private static final String SQL_PROCEDURES = """
            select distinct %1$s,procname,owner FROM sysprocedures WHERE isproc = 't' and mode='O'%2$s
            """;

    private static final String SQL_PACKAGE_COUNT = """
            SELECT COUNT(distinct procname) FROM sysprocedures WHERE mode='O' and retsize=0
            """;

    private static final String SQL_PACKAGES = """
            select %s,procname,owner,count(*) FROM sysprocedures WHERE mode='O' and retsize=0 group by 1,2,3 order by 1,2
            """;

    private static final String SQL_PRIMARY_KEY_COLUMNS = """
            select trim(case when i.part1>0 then (select colname from syscolumns where colno=i.part1 and tabid=i.tabid) else '' end)||
            trim(case when i.part2>0 then (select ','||colname from syscolumns where colno=i.part2 and tabid=i.tabid) else '' end)||
            trim(case when i.part3>0 then (select ','||colname from syscolumns where colno=i.part3 and tabid=i.tabid) else '' end)||
            trim(case when i.part4>0 then (select ','||colname from syscolumns where colno=i.part4 and tabid=i.tabid) else '' end)||
            trim(case when i.part5>0 then (select ','||colname from syscolumns where colno=i.part5 and tabid=i.tabid) else '' end)||
            trim(case when i.part6>0 then (select ','||colname from syscolumns where colno=i.part6 and tabid=i.tabid) else '' end)||
            trim(case when i.part7>0 then (select ','||colname from syscolumns where colno=i.part7 and tabid=i.tabid) else '' end)||
            trim(case when i.part8>0 then (select ','||colname from syscolumns where colno=i.part8 and tabid=i.tabid) else '' end)||
            trim(case when i.part9>0 then (select ','||colname from syscolumns where colno=i.part9 and tabid=i.tabid) else '' end)||
            trim(case when i.part10>0 then (select ','||colname from syscolumns where colno=i.part10 and tabid=i.tabid) else '' end)||
            trim(case when i.part11>0 then (select ','||colname from syscolumns where colno=i.part11 and tabid=i.tabid) else '' end)||
            trim(case when i.part12>0 then (select ','||colname from syscolumns where colno=i.part12 and tabid=i.tabid) else '' end)||
            trim(case when i.part13>0 then (select ','||colname from syscolumns where colno=i.part13 and tabid=i.tabid) else '' end)||
            trim(case when i.part14>0 then (select ','||colname from syscolumns where colno=i.part14 and tabid=i.tabid) else '' end)||
            trim(case when i.part15>0 then (select ','||colname from syscolumns where colno=i.part15 and tabid=i.tabid) else '' end)||
            trim(case when i.part16>0 then (select ','||colname from syscolumns where colno=i.part16 and tabid=i.tabid) else '' end)
            from systables t, sysconstraints c, sysindexes i
            where t.tabid=c.tabid
            and t.tabid=i.tabid
            and t.tabtype='T'
            and c.constrtype='P'
            and c.idxname = i.idxname
            and t.tabname=?
            """;

    @Override
    public List<String> getPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String indexColumns = runner.queryOne(SQL_PRIMARY_KEY_COLUMNS, List.of(normalizeTableLookupName(tableName)), rs -> rs.getString(1));
        if (indexColumns == null || indexColumns.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String column : indexColumns.split(",")) {
            String normalized = normalizeIdentifier(column);
            if (!normalized.isEmpty()) {
                result.add(normalized);
            }
        }
        return result;
    }

    /**
     * Marks the primary-key columns on the given column metadata. The
     * {@code colattr = 128} bit in syscolumns only means "NOT NULL by primary
     * key", so the columns tab must use the same sysconstraints-based lookup as
     * the DDL tab instead.
     */
    protected final void applyPrimaryKeyFlags(Connection conn, String tableName, ArrayList<ColumnsInfo> columns) throws SQLException {
        if (columns == null || columns.isEmpty()) {
            return;
        }
        Set<String> pkColumns = new HashSet<>();
        for (String column : getPrimaryKeyColumns(conn, tableName)) {
            pkColumns.add(normalizeIdentifier(column));
        }
        for (ColumnsInfo column : columns) {
            column.setIsPK(pkColumns.contains(normalizeIdentifier(column.getColName())));
        }
    }

    public List<User> getUsers(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_USERS, null, rs -> new User(rs.getString(1)));
    }

    @Override
    public boolean supportsUsers(Connect connect) {
        return connect != null && systemOwnerName().equalsIgnoreCase(connect.getUsername());
    }

    public List<Database> getDatabases(Connection conn) throws SQLException {
        try {
            return queryDatabases(conn, SQL_DATABASES_DEFAULT.formatted(systemOwnerName()));
        } catch (SQLException e) {
            log.error("Exception caught and handled by fallback (no rethrow)", e);
            if (e != null && e.getErrorCode() == -201) {
                return queryDatabases(conn, SQL_DATABASES_FALLBACK.formatted(systemOwnerName()));
            }
            throw e;
        }
    }

    private List<Database> queryDatabases(Connection conn, String sql) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(sql, null, rs -> {
            Database database = new Database(rs.getString(1));
            database.setDbOwner(rs.getString(2));
            database.setDbCreated(rs.getString(3));
            database.setDbSpace(rs.getString(4));
            database.setDbLog(rs.getString(5));
            database.setDbUseGLU(rs.getString(6));
            database.setDbLocale(rs.getString(7));
            database.setDbSize(rs.getString(8));
            return database;
        });
    }

    public CatalogNode getDatabaseInfo(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(SQL_DATABASE_INFO, List.of(databaseName, databaseName), rs -> {
            Database database = new Database(rs.getString(1));
            database.setDbOwner(rs.getString(2));
            database.setDbCreated(rs.getString(3));
            database.setDbSpace(rs.getString(4));
            database.setDbLog(rs.getString(5));
            database.setDbUseGLU(rs.getString(6));
            database.setDbLocale(rs.getString(7));
            database.setDbSize(rs.getString(8));
            return database;
        });
    }

    public int getUserTablesCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_USER_TABLES_COUNT, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public String getUserTablesSize(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(SQL_USER_TABLES_SIZE, List.of(databaseName), rs -> rs.getString(1));
    }

    @Override
    public TableFolderSizes getTableFolderSizes(Connection conn, String databaseName)
            throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        TableFolderSizes sizes = runner.queryOne(SQL_TABLE_FOLDER_SIZES, List.of(databaseName),
                rs -> new TableFolderSizes(
                        rs.getString("user_size"),
                        rs.getString("system_size")));
        return sizes == null ? new TableFolderSizes(null, null) : sizes;
    }

    public int getSystemTablesCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_SYSTEM_TABLES_COUNT, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public String getSystemTablesSize(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(SQL_SYSTEM_TABLES_SIZE, List.of(databaseName), rs -> rs.getString(1));
    }

    public List<SysTable> getSystemTables(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_SYSTEM_TABLES.formatted(toSqlStringLiteral(databaseName));
        return runner.query(sql, List.of(databaseName), rs -> {
            SysTable table = new SysTable(rs.getString(2));
            table.setTableCatalog(rs.getString(1));
            table.setTableOwner(rs.getString(3));
            table.setCreateTime(rs.getString(4));
            table.setTableTypeCode(rs.getString(5));
            table.setLockType(rs.getString(6));
            table.setIsfragment(rs.getInt(7));
            table.setExtents(rs.getInt(8));
            table.setNrows(rs.getInt(9));
            table.setPagesize(rs.getInt(10));
            table.setNptotal(rs.getInt(11));
            table.setTotalsize(rs.getString(12));
            table.setNpdata(rs.getInt(13));
            table.setUsedsize(rs.getString(14));
            return table;
        });
    }

    public List<Table> getUserTables(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_USER_TABLES.formatted(toSqlStringLiteral(databaseName));
        return runner.query(sql, null, rs -> {
            Table table = new Table(rs.getString(2));
            table.setTableCatalog(rs.getString(1));
            table.setTableOwner(rs.getString(3));
            table.setCreateTime(rs.getString(4));
            table.setTableTypeCode(rs.getString(5));
            table.setLockType(rs.getString(6));
            table.setIsfragment(rs.getInt(7));
            table.setExtents(rs.getInt(8));
            table.setNrows(rs.getInt(9));
            table.setPagesize(rs.getInt(10));
            table.setNptotal(rs.getInt(11));
            table.setTotalsize(rs.getString(12));
            table.setNpdata(rs.getInt(13));
            table.setUsedsize(rs.getString(14));
            return table;
        });
    }

    public Table getTable(Connection conn, String databaseName, String tableName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_TABLE_DETAIL.formatted(toSqlStringLiteral(databaseName));
        return runner.queryOne(sql, List.of(tableName), rs -> {
            Table table = new Table(rs.getString(2));
            table.setTableCatalog(rs.getString(1));
            table.setTableOwner(rs.getString(3));
            table.setCreateTime(rs.getString(4));
            table.setTableTypeCode(rs.getString(5));
            table.setLockType(rs.getString(6));
            table.setIsfragment(rs.getInt(7));
            table.setExtents(rs.getInt(8));
            table.setNrows(rs.getInt(9));
            table.setPagesize(rs.getInt(10));
            table.setNptotal(rs.getInt(11));
            table.setTotalsize(rs.getString(12));
            table.setNpdata(rs.getInt(13));
            table.setUsedsize(rs.getString(14));
            return table;
        });
    }

    public String getTableComment(Connection conn, String tableName) throws SQLException {
        String sql = sqlTableComment();
        if (sql.isEmpty()) {
            return "";
        }
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String comment = runner.queryOne(sql, List.of(tableName), rs -> rs.getString(1));
        return comment == null ? "" : comment;
    }

    public List<Index> getIndexes(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_INDEXES.formatted(toSqlStringLiteral(databaseName), idxFirstChar("i.idxname"));
        return runner.query(sql, List.of(databaseName), rs -> {
            Index index = new Index(rs.getString(2));
            index.setDatabase(rs.getString(1));
            index.setTabname(rs.getString(3));
            index.setCols(rs.getString(4));
            index.setIdxtype(rs.getString(5));
            index.setLevels(rs.getString(6));
            index.setUniqvalues(rs.getString(7));
            index.setPagesize(rs.getString(8));
            index.setTotalpages(rs.getString(9));
            index.setTotalsize(rs.getString(10));
            index.setIsdisabled(rs.getString(11).equals("E") ? false : true);
            // 内部名（MySQL 模式为 表名$$索引名；树显示的是截取名）：DROP/RENAME 需要用内部名
            index.setInternalName(rs.getString(12));
            return index;
        });
    }

    @Override
    public List<MetadataObjectRef> getObjectReferences(Connection conn,
                                                        String databaseName,
                                                        MetadataObjectKind kind) throws SQLException {
        if (kind == MetadataObjectKind.SYSTEM_TABLE) {
            return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS).query("""
                    SELECT trim(tabname)
                    FROM systables
                    WHERE tabid <= (
                              SELECT tabid FROM systables WHERE tabname = ' VERSION'
                          )
                    ORDER BY tabname
                    """, null, rs -> new MetadataObjectRef(rs.getString(1)));
        }
        if (kind == MetadataObjectKind.TABLE) {
            /*
             * GBase/Informix JDBC 的 getTables 会逐表读取完整元数据；testdb
             * 2689 张表实测约 7 秒。列表只需要 systables 的名称。
             */
            String sql = """
                    SELECT trim(tabname)
                    FROM systables
                    WHERE tabid > (
                              SELECT tabid FROM systables WHERE tabname = ' VERSION'
                          )
                      AND tabtype IN ('T', 'E')
                    ORDER BY tabname
                    """;
            return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS)
                    .query(sql, null, rs -> new MetadataObjectRef(rs.getString(1)))
                    .stream()
                    .filter(ref -> ref.name() != null && !ref.name().isBlank())
                    .toList();
        }
        if (kind == MetadataObjectKind.VIEW) {
            return simpleTableReferences(conn, "V");
        }
        if (kind == MetadataObjectKind.SEQUENCE) {
            return simpleTableReferences(conn, "Q");
        }
        if (kind == MetadataObjectKind.SYNONYM) {
            return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS).query("""
                    SELECT trim(tabname)
                    FROM systables
                    WHERE tabid > (
                              SELECT tabid FROM systables WHERE tabname = ' VERSION'
                          )
                      AND tabtype IN ('P', 'S')
                    ORDER BY tabname
                    """, null, rs -> new MetadataObjectRef(rs.getString(1)));
        }
        if (kind == MetadataObjectKind.TRIGGER) {
            return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS).query("""
                    SELECT trim(trigname), trim(tabname)
                    FROM systriggers t
                    JOIN systables st ON st.tabid = t.tabid
                    ORDER BY trigname
                    """, null, rs -> new MetadataObjectRef(
                    rs.getString(1), rs.getString(2)));
        }
        if (kind == MetadataObjectKind.FUNCTION
                || kind == MetadataObjectKind.PROCEDURE
                || kind == MetadataObjectKind.PACKAGE) {
            boolean filterType = kind != MetadataObjectKind.PACKAGE
                    && hasSysProcTypeColumn(conn);
            String sql;
            if (kind == MetadataObjectKind.PACKAGE) {
                sql = """
                        SELECT DISTINCT trim(procname)
                        FROM sysprocedures
                        WHERE mode = 'O' AND retsize = 0
                        ORDER BY 1
                        """;
            } else {
                String procedureFlag = kind == MetadataObjectKind.FUNCTION ? "f" : "t";
                String typeFilter = filterType ? " and type == 0" : "";
                sql = """
                        SELECT DISTINCT trim(procname)
                        FROM sysprocedures
                        WHERE isproc = '%s' AND mode = 'O'%s
                        ORDER BY 1
                        """.formatted(procedureFlag, typeFilter);
            }
            return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS)
                    .query(sql, null, rs -> new MetadataObjectRef(rs.getString(1)));
        }
        if (kind == MetadataObjectKind.TYPE
                || kind == MetadataObjectKind.QUEUE
                || kind == MetadataObjectKind.JOB
                || kind == MetadataObjectKind.RECYCLE_BIN) {
            return List.of();
        }
        if (kind != MetadataObjectKind.INDEX) {
            return MetadataRepository.super.getObjectReferences(conn, databaseName, kind);
        }
        /*
         * 迁移列表只需要索引名和宿主表。完整索引查询还会拼接最多 16 个列名
         * 子查询并访问 sysmaster 计算空间，全选对象时不应承担这些成本。
         */
        String sql = """
                SELECT i.idxname, t.tabname
                FROM systables t
                JOIN sysindexes i ON i.tabid = t.tabid
                WHERE t.tabid > (
                          SELECT tabid FROM systables WHERE tabname = ' VERSION'
                      )
                  AND i.idxname IS NOT NULL
                  AND i.idxname NOT LIKE ' %'
                ORDER BY t.tabname, i.idxname
                """;
        return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS)
                .query(sql, null, rs -> new MetadataObjectRef(
                        displayIndexName(rs.getString("idxname")),
                        rs.getString("tabname") == null ? "" : rs.getString("tabname").trim()))
                .stream()
                .filter(ref -> ref.name() != null && !ref.name().isBlank())
                .toList();
    }

    private List<MetadataObjectRef> simpleTableReferences(Connection conn,
                                                          String tableType) throws SQLException {
        return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS).query("""
                SELECT trim(tabname)
                FROM systables
                WHERE tabid > (
                          SELECT tabid FROM systables WHERE tabname = ' VERSION'
                      )
                  AND tabtype = ?
                ORDER BY tabname
                """, List.of(tableType), rs -> new MetadataObjectRef(rs.getString(1)));
    }

    private static String displayIndexName(String rawName) {
        String name = rawName == null ? "" : rawName.trim();
        int separator = name.indexOf("$$");
        return separator >= 0 ? name.substring(separator + 2).trim() : name;
    }

    public int getIndexCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_INDEX_COUNT.formatted(idxFirstChar("i.idxname")), null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public String getIndexSize(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(SQL_INDEX_SIZE.formatted(idxFirstChar("s.idxname")), null, rs -> rs.getString(1));
    }

    @Override
    public String getIndexSize(Connection conn, String databaseName) throws SQLException {
        if (databaseName == null || databaseName.isBlank()) {
            return getIndexSize(conn);
        }
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.queryOne(SQL_INDEX_SIZE_BY_DATABASE.formatted(idxFirstChar("s.idxname")),
                List.of(databaseName), rs -> rs.getString(1));
    }

    public Index getIndex(Connection conn, String databaseName, String indexName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_INDEX.formatted(toSqlStringLiteral(databaseName), idxFirstChar("i.idxname"));
        return runner.queryOne(sql, List.of(indexName), rs -> {
            Index index = new Index(rs.getString(2));
            index.setDatabase(rs.getString(1));
            index.setTabname(rs.getString(3));
            index.setCols(rs.getString(4));
            index.setIdxtype(rs.getString(5));
            index.setLevels(rs.getString(6));
            index.setUniqvalues(rs.getString(7));
            index.setPagesize(rs.getString(8));
            index.setTotalpages(rs.getString(9));
            index.setTotalsize(rs.getString(10));
            index.setIsdisabled(rs.getString(11).equals("E") ? false : true);
            return index;
        });
    }

    public int getSequenceCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_SEQUENCE_COUNT, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public List<Sequence> getSequences(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_SEQUENCES.formatted(toSqlStringLiteral(databaseName));
        return runner.query(sql, null, rs -> {
            Sequence sequence = new Sequence(rs.getString(2));
            sequence.setDatabase(rs.getString(1));
            sequence.setMinValue(BigInteger.valueOf(rs.getLong(3)));
            sequence.setMaxValue(BigInteger.valueOf(rs.getLong(4)));
            sequence.setIncValue(BigInteger.valueOf(rs.getLong(5)));
            sequence.setCache(rs.getInt(6));
            sequence.setNextVal(BigInteger.valueOf(rs.getLong(7)));
            sequence.setCreated(rs.getString(8));
            return sequence;
        });
    }

    public List<Sequence> getSequences(Connection conn, Database database) throws SQLException {
        return getSequences(conn, database.getName());
    }

    public int getSynonymCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_SYNONYM_COUNT, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public List<Synonym> getSynonyms(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_SYNONYMS.formatted(toSqlStringLiteral(databaseName));
        return runner.query(sql, null, rs -> {
            Synonym synonym = new Synonym(rs.getString(2));
            synonym.setDatabase(rs.getString(1));
            synonym.setSynonymType(rs.getString(3));
            synonym.setCreated(rs.getString(4));
            return synonym;
        });
    }

    public int getTriggerCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_TRIGGER_COUNT, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public List<Trigger> getTriggers(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_TRIGGERS.formatted(toSqlStringLiteral(databaseName));
        return runner.query(sql, null, rs -> {
            Trigger trigger = new Trigger(rs.getString(3));
            trigger.setDatabase(rs.getString(1));
            trigger.setTableName(rs.getString(2));
            trigger.setTriggerType(rs.getString(4));
            trigger.setIsdisabled(rs.getString(5).equals("E") ? false : true);
            return trigger;
        });
    }

    public Trigger getTrigger(Connection conn, String databaseName, String triggerName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_TRIGGER.formatted(toSqlStringLiteral(databaseName));
        return runner.queryOne(sql, List.of(triggerName), rs -> {
            Trigger trigger = new Trigger(rs.getString(3));
            trigger.setDatabase(rs.getString(1));
            trigger.setTableName(rs.getString(2));
            trigger.setTriggerType(rs.getString(4));
            trigger.setIsdisabled(rs.getString(5).equals("E") ? false : true);
            return trigger;
        });
    }

    public int getViewCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_VIEW_COUNT, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public List<View> getViews(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_VIEWS.formatted(toSqlStringLiteral(databaseName));
        return runner.query(sql, null, rs -> {
            View view = new View(rs.getString(2));
            view.setDbname(rs.getString(1));
            view.setOwner(rs.getString(3));
            view.setCreateTime(rs.getString(4));
            return view;
        });
    }

    public int getSystemDualTabId(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_SYS_DUAL_TABID, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public boolean hasSysProcTypeColumn(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_SYS_PROC_HAS_TYPE, null, rs -> rs.getInt(1));
        return value != null && value == 1;
    }

    public int getFunctionCount(Connection conn, boolean filterType) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = String.format(SQL_FUNCTION_COUNT, filterType ? " and type==0" : "");
        Integer value = runner.queryOne(sql, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public List<Function> getFunctions(Connection conn, String databaseName, boolean filterType) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_FUNCTIONS.formatted(toSqlStringLiteral(databaseName), filterType ? " and type==0" : "");
        return runner.query(sql, null, rs -> {
            Function function = new Function(rs.getString(2));
            function.setDatabase(rs.getString(1));
            function.setOwner(rs.getString(3));
            return function;
        });
    }

    public int getProcedureCount(Connection conn, boolean filterType) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = String.format(SQL_PROCEDURE_COUNT, filterType ? " and type==0" : "");
        Integer value = runner.queryOne(sql, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public List<Procedure> getProcedures(Connection conn, String databaseName, boolean filterType) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_PROCEDURES.formatted(toSqlStringLiteral(databaseName), filterType ? " and type==0" : "");
        return runner.query(sql, null, rs -> {
            Procedure procedure = new Procedure(rs.getString(2));
            procedure.setDatabase(rs.getString(1));
            procedure.setOwner(rs.getString(3));
            return procedure;
        });
    }

    public int getPackageCount(Connection conn) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer value = runner.queryOne(SQL_PACKAGE_COUNT, null, rs -> rs.getInt(1));
        return value == null ? 0 : value;
    }

    public List<DBPackage> getPackages(Connection conn, String databaseName) throws SQLException {
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        String sql = SQL_PACKAGES.formatted(toSqlStringLiteral(databaseName));
        return runner.query(sql, null, rs -> {
            DBPackage dbpackage = new DBPackage(rs.getString(2));
            dbpackage.setDatabase(rs.getString(1));
            dbpackage.setOwner(rs.getString(3));
            if (rs.getInt(4) == 1) {
                dbpackage.setIsEmpty(true);
            } else {
                dbpackage.setIsEmpty(false);
            }
            return dbpackage;
        });
    }

    public List<String> getStorageSpacesForCreateDatabase(Connection conn) throws SQLException {
        //如果连接的上一步操作是切库且报错了，如没有权限，当前连接是没有库的，直接执行会报错，需要先切到sysmaster库
        //用 setDatabase 而非 changeDatabase：GBase 8S 会在切库后补 set environment sqlmode 'gbase'
        //（mysql 默认库经 sysdbopen 把会话切成了 mysql 模式，本查询是 gbase 语法会报 -201）
        setDatabase(conn, "sysmaster");
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        return runner.query(SQL_DBSPACE_FOR_CREATE_DATABASE, null, rs ->
                rs.getString(1) + "(" + rs.getString(2)
                + rs.getString(3)
                        .replace("autoextendable", I18n.t("dbspace.autoextendable", "自动扩展"))
                        .replace("Free", I18n.t("dbspace.free", "可用"))
                + ")"

        );
    }

    public void changeDatabase(Connection conn, String databaseName) throws SQLException {
        try (java.sql.Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("database " + databaseName);
        }
    }

    public void setDatabase(Connection conn, String databaseName) throws SQLException {
        try (java.sql.PreparedStatement pstmt = conn.prepareStatement("database ?")) {
            pstmt.setString(1, databaseName);
            pstmt.executeUpdate();
        }
        String postStatement = postSetDatabaseStatement();
        if (postStatement != null) {
            try (java.sql.PreparedStatement pstmt = conn.prepareStatement(postStatement)) {
                pstmt.executeUpdate();
            }
            catch (SQLException e) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", e);
                // ignore
            }
        }
    }

    public List<String> getIndexColumnsForTable(Connection conn, String tableName) throws SQLException {
        String fetchSql = """
                SELECT
                trim( case when i.part1 > 0 then( select colname from syscolumns where colno = i.part1 and tabid = i.tabid ) else '' end )|| trim( case when i.part2 > 0 then( select ',' || colname from syscolumns where colno = i.part2 and tabid = i.tabid ) else '' end )|| trim( case when i.part3 > 0 then( select ',' || colname from syscolumns where colno = i.part3 and tabid = i.tabid ) else '' end )|| trim( case when i.part4 > 0 then( select ',' || colname from syscolumns where colno = i.part4 and tabid = i.tabid ) else '' end )|| trim( case when i.part5 > 0 then( select ',' || colname from syscolumns where colno = i.part5 and tabid = i.tabid ) else '' end )|| trim( case when i.part6 > 0 then( select ',' || colname from syscolumns where colno = i.part6 and tabid = i.tabid ) else '' end )|| trim( case when i.part7 > 0 then( select ',' || colname from syscolumns where colno = i.part7 and tabid = i.tabid ) else '' end )|| trim( case when i.part8 > 0 then( select ',' || colname from syscolumns where colno = i.part8 and tabid = i.tabid ) else '' end )|| trim( case when i.part9 > 0 then( select ',' || colname from syscolumns where colno = i.part9 and tabid = i.tabid ) else '' end )|| trim( case when i.part10 > 0 then( select ',' || colname from syscolumns where colno = i.part10 and tabid = i.tabid ) else '' end )|| trim( case when i.part11 > 0 then( select ',' || colname from syscolumns where colno = i.part11 and tabid = i.tabid ) else '' end )|| trim( case when i.part12 > 0 then( select ',' || colname from syscolumns where colno = i.part12 and tabid = i.tabid ) else '' end )|| trim( case when i.part13 > 0 then( select ',' || colname from syscolumns where colno = i.part13 and tabid = i.tabid ) else '' end )|| trim( case when i.part14 > 0 then( select ',' || colname from syscolumns where colno = i.part14 and tabid = i.tabid ) else '' end )|| trim( case when i.part15 > 0 then( select ',' || colname from syscolumns where colno = i.part15 and tabid = i.tabid ) else '' end )|| trim( case when i.part16 > 0 then( select ',' || colname from syscolumns where colno = i.part16 and tabid = i.tabid ) else '' end )
                from
                systables t  join sysindexes i on
                t.tabid = i.tabid
                where
                t.tabtype = 'T'
                and tabname=?
                """;
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        List<String> indexRows = runner.query(
                fetchSql, List.of(tableName), rs -> rs.getString(1));
        java.util.Map<String, String> columns = new java.util.LinkedHashMap<>();
        for (String row : indexRows) {
            if (row == null || row.isBlank()) {
                continue;
            }
            for (String column : row.split(",")) {
                String trimmed = column.trim();
                if (!trimmed.isEmpty()) {
                    columns.putIfAbsent(trimmed.toUpperCase(java.util.Locale.ROOT), trimmed);
                }
            }
        }
        return new ArrayList<>(columns.values());
    }

    /**
     * 外键清单：复用方言 DDL 打印同款的 sysconstraints/sysreferences 查询
     * （GBase/Informix 的 JDBC 元数据对外键支持不全，所以走系统目录现有查询）。
     * 列名由 indexkeys 的 1 基列序号解码（与 DDL 打印的 getIdxCols 同一编码）。
     */
    @Override
    public List<MetadataObjectRef> getForeignKeyReferences(Connection conn, String databaseName)
            throws SQLException {
        String sql = """
                SELECT fk_c.constrname, fk_t.tabname
                FROM sysconstraints fk_c, systables fk_t, sysobjstate obj
                WHERE fk_c.tabid = fk_t.tabid
                  AND fk_c.constrname = obj.name
                  AND obj.objtype = 'C'
                  AND fk_c.constrtype = 'R'
                ORDER BY fk_t.tabname, fk_c.constrname
                """;
        return new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS)
                .query(sql, null, rs -> new MetadataObjectRef(
                        normalizeForeignKeyName(rs.getString("constrname")),
                        rs.getString("tabname") == null ? "" : rs.getString("tabname").trim()))
                .stream()
                .filter(ref -> ref.name() != null && !ref.name().isBlank())
                .toList();
    }

    @Override
    public List<ForeignKey> getTableForeignKeys(Connection conn, String tableName) throws SQLException {
        if (conn == null || tableName == null || tableName.isBlank()) {
            return List.of();
        }
        String fkSql = """
                SELECT fk_c.constrname, fk_t.tabname AS fktabname,
                       cast(fk_i.indexkeys as lvarchar) AS fk_keys,
                       pk_t.tabname AS pktabname, cast(pk_i.indexkeys as lvarchar) AS pk_keys
                FROM sysconstraints fk_c, systables fk_t, sysindices fk_i, sysreferences fk_r,
                     sysconstraints pk_c, systables pk_t, sysindices pk_i, sysobjstate obj
                WHERE fk_c.tabid = fk_t.tabid
                  AND fk_c.constrname = obj.name
                  AND obj.objtype = 'C'
                  AND fk_t.tabname = ?
                  AND fk_c.constrtype = 'R'
                  AND fk_c.idxname = fk_i.idxname
                  AND fk_c.constrid = fk_r.constrid
                  AND fk_r.PRIMARY = pk_c.constrid
                  AND pk_c.tabid = pk_t.tabid
                  AND pk_c.idxname = pk_i.idxname
                """;
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        List<String[]> rows = runner.query(fkSql, List.of(normalizeTableLookupName(tableName)),
                rs -> new String[]{
                        rs.getString("constrname"), rs.getString("fktabname"), rs.getString("fk_keys"),
                        rs.getString("pktabname"), rs.getString("pk_keys")});
        if (rows.isEmpty()) {
            rows = runner.query(fkSql.replace("AND fk_t.tabname = ?", "AND lower(fk_t.tabname) = lower(?)"),
                    List.of(normalizeTableLookupName(tableName)),
                    rs -> new String[]{
                            rs.getString("constrname"), rs.getString("fktabname"), rs.getString("fk_keys"),
                            rs.getString("pktabname"), rs.getString("pk_keys")});
        }
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, List<String>> columnsCache = new HashMap<>();
        List<ForeignKey> result = new ArrayList<>();
        for (String[] row : rows) {
            String fkName = normalizeForeignKeyName(row[0]);
            String fkTable = row[1] == null ? "" : row[1].trim();
            String pkTable = row[3] == null ? "" : row[3].trim();
            if (fkName.isEmpty() || fkTable.isEmpty() || pkTable.isEmpty()) {
                continue;
            }
            List<String> fkColumns = columnsCache.computeIfAbsent(fkTable,
                    t -> tableColumnNamesQuiet(conn, t));
            List<String> pkColumns = columnsCache.computeIfAbsent(pkTable,
                    t -> tableColumnNamesQuiet(conn, t));
            ForeignKey foreignKey = new ForeignKey(fkName);
            foreignKey.setTableName(fkTable);
            foreignKey.setRefTableName(pkTable);
            foreignKey.setColumns(decodeIndexKeys(row[2], fkColumns));
            foreignKey.setRefColumns(decodeIndexKeys(row[4], pkColumns));
            // 现有查询不带 ON DELETE/UPDATE 规则（与方言 DDL 打印一致），规则留空
            result.add(foreignKey);
        }
        return result;
    }

    private static String normalizeForeignKeyName(String name) {
        if (name == null) {
            return "";
        }
        String value = name.trim();
        int separator = value.lastIndexOf("$$");
        return separator >= 0 ? value.substring(separator + 2) : value;
    }

    /** 表的列名清单（按 colno 有序，供 indexkeys 解码）；读取失败返回空清单。 */
    private static List<String> tableColumnNamesQuiet(Connection conn, String tableName) {
        try {
            SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
            return runner.query("""
                    SELECT trim(c.colname) FROM syscolumns c, systables t
                    WHERE c.tabid = t.tabid AND lower(t.tabname) = lower(?)
                    ORDER BY c.colno
                    """, List.of(tableName), rs -> rs.getString(1));
        } catch (Exception e) {
            return List.of();
        }
    }

    /** indexkeys 文本（如 "1 [1], -3 [1]"）解码为列名清单：逗号分隔、空格前整数的绝对值为 1 基列序号（负值=DESC，外键无需排序）。 */
    private static String decodeIndexKeys(String indexKeys, List<String> columnNames) {
        if (indexKeys == null || columnNames == null || columnNames.isEmpty()) {
            return "";
        }
        StringBuilder columns = new StringBuilder();
        for (String part : indexKeys.trim().split(",(?![^()]*+\\))")) {
            String token = part.trim();
            if (token.isEmpty() || token.startsWith("<")) {
                continue; // 函数索引键不会出现在外键上，防御跳过
            }
            int space = token.indexOf(' ');
            int colno;
            try {
                colno = Integer.parseInt(space > 0 ? token.substring(0, space) : token);
            } catch (NumberFormatException e) {
                continue;
            }
            int position = Math.abs(colno) - 1;
            if (position < 0 || position >= columnNames.size()) {
                continue;
            }
            if (columns.length() > 0) {
                columns.append(", ");
            }
            columns.append(columnNames.get(position));
        }
        return columns.toString();
    }

    /** 表级 sqlmode：取 systables.flags 的 16384（Oracle）/65536（MySQL）位，其余为 "GBase"。 */
    @Override
    public String getTableSqlMode(Connection conn, String tableName) throws SQLException {
        if (conn == null || tableName == null || tableName.isBlank()) {
            return null;
        }
        SqlRunner runner = new SqlRunner(conn, DEFAULT_QUERY_TIMEOUT_SECONDS);
        Integer flags = runner.queryOne("SELECT t.flags FROM systables t WHERE t.tabname = ?",
                List.of(normalizeTableLookupName(tableName)), rs -> rs.getInt(1));
        if (flags == null) {
            return null;
        }
        if ((flags & 16384) == 16384) {
            return "Oracle";
        }
        if ((flags & 65536) == 65536) {
            return "MySQL";
        }
        return "GBase";
    }

    private static String normalizeTableLookupName(String tableName) {
        if (tableName == null) {
            return "";
        }
        String normalized = tableName.trim();
        int dotIndex = normalized.lastIndexOf('.');
        if (dotIndex >= 0 && dotIndex < normalized.length() - 1) {
            normalized = normalized.substring(dotIndex + 1);
        }
        if (normalized.startsWith("\"") && normalized.endsWith("\"") && normalized.length() >= 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.trim();
    }

    private static String normalizeIdentifier(String identifier) {
        return identifier == null ? "" : identifier.trim().replace("\"", "").toLowerCase();
    }

    protected static String toSqlStringLiteral(String value) {
        if (value == null) {
            return "''";
        }
        return "'" + value.replace("'", "''") + "'";
    }
}
