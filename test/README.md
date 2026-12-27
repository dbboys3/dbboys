# dbboys SQL 解析测试

该项目没有 Maven/Gradle，也没有预置 JUnit，因此测试目录使用一个零依赖的
轻量测试框架：`com.dbboys.test.TestRunner` 会自动扫描编译产物中以
`Test` 结尾的类，并执行所有标注 `@Test` 的公有无参方法。

## 运行

Windows：

```bat
test\run-tests.bat
```

Linux / macOS：

```sh
test/run-tests.sh
```

脚本会先编译 SQL 解析器相关源码与测试代码到 `test/build/classes`，然后运行
`com.dbboys.test.TestRunner`。测试失败时进程退出码为 1。

## Live 测试配置

实机测试从 `test/live-test/live-test.properties` 读取逻辑连接名称、安装包和
命令行工具路径。该文件只包含可提交的名称与测试参数。

live-test 按数据库分目录存放，公共连接配置放在 `common/`：

```text
test/live-test/
  live-test.properties
  common/LiveTestConfig.java
  common/mysql_all_objects.sql
  common/oracle_all_objects.sql
  common/gbase8s_all_objects.sql
  common/informix_all_objects.sql
  common/postgresql_all_objects.sql
  common/kingbase_all_objects.sql
  common/opengauss_all_objects.sql
  common/gbase8c_all_objects.sql
  common/db2_all_objects.sql
  common/sqlserver_all_objects.sql
  common/dameng_all_objects.sql
  common/sqlite_all_objects.sql
  mysql/MysqlFullTypeFixture.java
  mysql/MysqlFullTypeCreateLiveTest.java
  mysql/config/parent.ddl.sql
  mysql/config/full_type.ddl.sql
  oracle/OracleFullTypeFixture.java
  oracle/OracleFullTypeCreateLiveTest.java
  oracle/OracleTableStructureTimingLiveTest.java
  oracle/OracleLobPreviewLiveTest.java
  oracle/OracleRowidEditabilityLiveTest.java
  oracle/OracleRawToGbase8sMappingLiveTest.java
  oracle/config/parent.ddl.sql
  oracle/config/full_type.ddl.sql
  dameng/DamengTableStructureTimingLiveTest.java
  migration/MysqlToGbase8sMigrationLiveTest.java
  migration/mysql_to_gbase8s_mysql.properties
  migration/OracleToGbase8sOracleMigrationLiveTest.java
  migration/oracle_to_gbase8s_oracle.properties
  migration/CrossDbMatrixMigrationLiveTest.java
```

`common/` 下每种数据库一个 `*_all_objects.sql`，覆盖该方言支持的全部对象
类型并尽量覆盖各种用法：全类型列（数值/字符/日期时间/LOB/JSON 等）、
常量/表达式/当前时间默认值、自增/IDENTITY/SERIAL 列、STORED/VIRTUAL 生成列、
命名与无名 PK/UNIQUE/CHECK/FK（含级联规则）、表/列注释、独立索引（普通+唯一）、
序列完整选项、同义词、带过滤视图、触发器（行级、NEW/inserted 引用、
INSERT ON/AFTER INSERT 等形式）、函数与存储过程（IN/OUT/INOUT 参数）、
包（Oracle/达梦/KingbaseES）、对象类型（Oracle、SQL Server 别名类型与表类型、
PostgreSQL 枚举/域/复合类型）、调度作业与 AQ 队列（Oracle，需额外权限）、
GBase 8S 的三种 SQLMODE 对象切换。终止约定：普通语句行尾 ';'；
Oracle/达梦 PL/SQL 单元以单独一行 '/' 结束；Informix 族 SPL 例程以
END FUNCTION;/END PROCEDURE; 结束；PostgreSQL 系 plpgsql 体用美元引用
$$...$$；SQL Server 批内不使用 GO；MySQL 例程均为单语句体无需 DELIMITER。

MySQL DDL 已拆分为 `config/` 下的 SQL 配置文件。`MysqlFullTypeCreateLiveTest`
只验证 `db.mysql.connection` 上的建表、DDL 导出和回放；
`migration/` 下一个迁移测试对应一个 properties 配置。配置文件声明源端 SQL
位置、源端连接和目标端连接；当前 MySQL 到 GBase 8s MySQL 模式的迁移测试会在
目标端验证默认值、生成列、CHECK 和外键。

Oracle 目录采用相同结构：`OracleFullTypeCreateLiveTest` 验证
`db.oracle.connection` 上的创建/导出，`OracleToGbase8sOracleMigrationLiveTest`
按独立配置迁移到 `db.gbase8s.oracle.connection`。

`migration/CrossDbMatrixMigrationLiveTest` 以各库 `common/*_all_objects.sql` 为
源 fixture，通过 `TableMigrationService` 执行多库两两跨族相互迁移并核对行数、
默认值/非空、生成列排除及数据内容（Oracle 的 `db.oracle.connection` 需指向库中
实际存在的连接名）。PG 系使用独立 schema `dbboys_mig_matrix`，MySQL 使用独立库
`dbboys_mig_test`，GBase 8S 在 `gbasedb` 下按三种 SQLMODE 切换 fixture，SQLite
使用 `test/build/sqlite-matrix/` 下的独立临时文件（不写 `data/dbboys.dat`）。
`GENERAL JDBC` 连接按产品约定不支持数据迁移，不纳入矩阵。GBase 8S 目标端按目标连接
会话默认 SQLMODE 迁移（不强切目标会话模式）。可选参数：
`--sources a,b`、`--targets a,b`、`--pairs a:b,c:d`、`--tables-only`、
`--self`（允许同名库自迁）、`--no-cleanup`（失败保留现场，排查用）。
指定 `--sources/--targets/--pairs` 时只初始化本次需要的 profile，避免不可达库连接重试拖慢启动。
结果逐对写入 `test/build/matrix-report/results.log` 和 `<源>_<目标>.log`。
矩阵 classpath 需将新编译的生产类目录放在 `bin` 之前，避免加载旧字节码。

`migration/MysqlOracleGbase8sTypeMigrationLiveTest` 专门做 MySQL、Oracle 与 GBase 8S
（gbase/mysql/oracle 三种 SQLMODE）的全字段类型非空样本与数据互迁严格校验：每个源端预置独立的
`mig_ft_*` / `MIG_FT_*` 表（所有类型列均写非空值，另含一行全 NULL 行），不做任何表/列排除或容错跳过，
通过 `TableMigrationService` 迁移 TABLE/INDEX/FK 后逐行按主键匹配、逐列比对值，并核对行数、列存在性、
NOT NULL、PK 集合及目标列类型。跨模式 GBase 8S 互迁时源在 `gbasedb`、目标落到同实例 `testdb` 库，
默认跑满 5 个端点两两组合共 20 对；`--pairs a:b` 可只跑指定配对。结果写入
`test/build/field-type-migration/summary.txt`、`column-mappings.csv` 和每对日志。

```powershell
$cp = @("test\build\live-test\classes", "resources", "lib\lib_modular\*",
        "lib\lib_nonmodular\*") +
      (Get-ChildItem extlib -Recurse -Filter *.jar | ForEach-Object FullName)
java -ea -cp ($cp -join ";") MysqlFullTypeCreateLiveTest
java -ea -cp ($cp -join ";") MysqlToGbase8sMigrationLiveTest
java -ea -cp ($cp -join ";") OracleFullTypeCreateLiveTest
java -ea -cp ($cp -join ";") OracleToGbase8sOracleMigrationLiveTest
```

数据库连接通过 `db.<逻辑名>.connection=<dbboys.dat连接名>` 引用，
SSH 连接通过 `ssh.<逻辑名>.connection=<dbboys.dat SSH连接名>` 引用。地址、账号、
密码、驱动和 JDBC 属性全部从 `data/dbboys.dat` 的 `t_connect`、`t_ssh` 记录读取。
数据库连接的 `c_props` 会由生产连接服务作为 JDBC 属性传给驱动。

配置中的每个 `db.*.connection` 和 `ssh.*.connection` 都使用按数据库类型、
实例角色或主机命名的唯一键，同一连接只出现一次。

也可以通过环境变量 `DBBOYS_LIVE_TEST_CONFIG` 或 JVM 参数
`-Ddbboys.live.config=路径` 指定其他配置文件。

## 覆盖范围

- `SqlParserUtil`：语句切分、可执行语句判断、大小写保护转换、SELECT 解析工具、
  光标位置语句范围、方言映射等。
- `SqlFormatter`：SELECT/JOIN/UNION/窗口函数/CTE/DDL/DML 格式化输出快照、
  幂等性（连续格式化结果稳定）、字符串与注释保真、正负数字面量、多语句脚本，
  以及方言块内容不被格式化破坏。
- 平台与模型：`DatabasePlatforms` 注册/大小写查找/必选解析/能力解析、
  `Connect`/`SshConnect`/`TreeData` 属性与 JSON 连接属性、`SqlErrorUtil`
  断连错误码分类、`ConnectionPropertyUtil` 连接属性支持与写入、`MD5Util`
  文件校验和、`I18n` 键值/回退/语言切换/中英文资源一致性。
- 默认解析器与 SQLite / 通用 JDBC 解析器：普通 SQL 语句切分、SQLite 触发器。
- SQL Server：`GO` 批分隔（含 `GO n`、大小写与缩进、字符串/注释内不生效）、
  `CREATE [OR ALTER] PROC/FUNCTION/TRIGGER` 的 BEGIN...END 体、匿名块、
  `BEGIN TRAN` 排除。
- DB2：SQL PL 例程（`CREATE [OR REPLACE] PROCEDURE/FUNCTION/TRIGGER`）的
  BEGIN...END 体、`BEGIN ATOMIC` 匿名复合语句、嵌套 `END IF`/`END WHILE`、
  无 BEGIN 的单表达式函数。
- Oracle / Dameng：PL/SQL 过程、函数、包、包体、触发器、匿名块、`AUTHID`、
  外部函数、`/` 结束符。
- MySQL：`DELIMITER`、存储过程/函数/触发器（含 `BEGIN...END` 复合体与 `RETURN`/`SELECT`/`INSERT` 单语句体）、游标与条件处理、事件。
- PostgreSQL：`$tag$` 美元引用、`DO` 块、`LANGUAGE plpgsql`、
  `LANGUAGE SQL BEGIN ATOMIC`、触发器、规则。
- Informix / GBase 8S：SPL 过程/函数（DEFINE/LET/IF/CASE/FOR/FOREACH/
  WHILE/CONTINUE/EXIT/RETURN WITH RESUME/ON EXCEPTION/TRACE/SYSTEM）、
  触发器（REFERENCING、WHEN、多动作、INSTEAD OF）、外部例程、三种注释风格、
  SQLMODE 切换。
- KingbaseES：连接参数与 JDBC URL 生成（默认 127.0.0.1:54321/test、
  `com.kingbase8.Driver`、`extlib/KINGBASE` 驱动路径）、默认连接属性 JSON、
  会话初始化（search_path 切换、跨库会话抛出 25P01 要求重连）、断连错误分类、
  重连回退库、系统库识别、DDL 辅助 SQL 生成（列增删改、SERIAL 归一、
  IDENTITY/DEFAULT/NOT NULL、建库建模式引号转义、对象重命名/删除、触发器
  开关 DO 块）、配置参数名校验，以及 PostgreSQL 系解析器一致性（美元引用、
  DO 块、plpgsql、触发器、规则、BEGIN ATOMIC）和迁移类型映射
  （KINGBASE 按 PostgreSQL 系归一化与目标类型映射）。
- 各方言连接行为（Oracle / MySQL / PostgreSQL / Dameng / GBase 8S / Informix /
  SQLite / DB2 / SQLServer / 通用 JDBC）：JDBC URL 生成与默认值、驱动类与
  extlib 驱动路径、默认端口/库/用户、会话目录推导（大写用户名、模式与库分离）、
  sessionInit（`setCatalog`、`set environment sqlmode`）、SYS 自动 SYSDBA、
  断连/重连错误分类（SQLState、厂商错误码）、重连回退库、通用 JDBC 从 jar 的
  `META-INF/services` 解析驱动类与 `isValid` 探测。
- `ErrorPositionSupport` 错误定位：Oracle `getErrorPosition`、PostgreSQL
  `ServerErrorMessage.getPosition`（1 基转 0 基）、SQL Server `getSQLServerError`
  行号、Informix SQLCA 字节偏移（UTF-8 换算）、SQLite `near "token"` /
  `no such table` 模式，以及引用 token/行号的通用消息回退。
- 迁移补充：SQLSERVER 目标类型映射（NVARCHAR/VARBINARY/DECIMAL 兜底与 warning）、
  DAMENG 按 Oracle 系建表（IDENTITY、COMMENT ON、SYSDATE）、GBase 8S 建表
  （SERIAL、LVARCHAR、注释跳过 warning）、SQLSERVER 建表脚本 ANSI 兜底 warning。
- KingbaseES 远程安装：ISO 后缀与 CPU 架构匹配（x86_64/aarch64、双标记名 ARM
  优先）、默认安装字段（路径/端口/编码/随机密码）、安装/卸载步骤规格。
- GBase 8c：连接参数与 gsjdbc4 URL 生成（默认 127.0.0.1:15400/postgres、
  `org.postgresql.Driver`、`extlib/GBASE 8C` 驱动路径）、断连错误分类、重连
  回退库、系统库识别（template0/template1/postgres）、共享
  `PostgreSqlFamilyDialectSql` DDL 辅助 SQL 生成、PostgreSQL 系解析器一致性
  与迁移类型映射（GBASE 8C 按 PostgreSQL 系归一化与目标类型映射），以及
  远程安装（.tar.gz 包后缀与 x86_64/aarch64 架构匹配、默认安装字段、
  安装/卸载步骤规格、密码复杂度满足 gs_install 的 8-16 位要求）。
  实机验证工具在 `test/live-test/`（SSH 执行工作流、JDBC 连通性），
  不随测试套件编译（`run-tests` 脚本已排除该目录），需手动 `javac`/`java` 运行。
  实机测试编译输出统一放在 `test/build/live-test/classes/`，不要写回
  `test/live-test/`。
- openGauss：连接参数与官方驱动 URL 生成（默认 127.0.0.1:5432/postgres、
  `org.opengauss.Driver`、`extlib/OPENGAUSS` 驱动路径、从 jar 的
  `META-INF/services` 解析驱动类）、断连错误分类、重连回退库、系统库识别、
  DDL 辅助 SQL 生成、OpenGaussFamily 继承链（parser/metadata/sqlexe/ddl/admin）
  与 PostgreSQL 系解析器一致性、迁移类型映射（OPENGAUSS 按 PostgreSQL 系
  归一化与目标类型映射），以及远程安装（openGauss-All .tar.gz 包后缀与
  x86_64/aarch64 架构匹配、默认安装字段、安装/卸载步骤规格、密码复杂度
  满足 gs_install 的 8-16 位要求）。实机验证工具在 `test/live-test/`
  （`OpenGaussLiveInstall` 调用生产 `OpenGaussRemoteWorkflow`），不随
  测试套件编译。
- `SqlContextAnalyzer`：补全上下文（字符串/注释禁用、FROM/JOIN、点限定符）。

新增测试类只需放入 `test` 目录并命名为 `*Test.java`，下次运行时会被自动发现。

## 文档依据

各数据库用例参考官方语法文档中的语法与示例补充：

- Oracle：Oracle Database SQL Language Reference 11.2（`E11882_01` 中
  `e41084`）与 PL/SQL Language Reference（`e25519`），已解包到
  `build/oracle-doc`。
- MySQL：MySQL 5.7 Reference Manual（`refman-5.7-en.html-chapter`），
  文本提取到 `build/mysql-doc`。
- PostgreSQL：PostgreSQL 14 官方源码文档
  `doc/src/sgml/ref/*.sgml`，已解包到 `build/pg-doc`。
- SQLite：sqlite.org 官方 SQL Language 页面（`lang_*.html`），
  文本提取到 `build/sqlite-doc`。
- Dameng：DM8 SQL 手册（`DM8 SQL.pdf`），文本提取到 `build/pdf/dm8_sql.txt`。

以上产物都位于 `build` 目录（被 git 忽略）。

`test/run-tests.bat` 会额外编译 `model` 包、core 平台接口和上述工具类，
并把 `resources/i18n` 属性文件复制到测试类路径，类路径包含
`lib/lib_modular/*` 与 `lib/lib_nonmodular/*`。

## 测试过程中修复的问题

编写测试时发现并修复了三个解析器相关问题：

- Oracle / Informix 的 `multiLineEndPattern` 中 `(?m)^\\s*/\\s*$` 会把多行模式
  泄漏到整个正则，导致 `END;` 在任意行尾都被当作语句结束，包体等含内部
  `END;` 的对象会被误判为多条语句；已改为作用域限定 `(?m:^\\s*/\\s*$)`。
- 语句切分器现在跟踪括号深度，Informix/GBase 触发器动作列表内以分号分隔的
  多个动作不再被拆成多条语句。
- 语句切分器在 `END;` 后遇到 `FUNCTION` / `PROCEDURE` 时会继续保留同一段，
  Oracle/Dameng 包体中多个内部子程序不再被误判为多条语句。
- Oracle/Dameng 的 `AUTHID CURRENT_USER` / `AUTHID DEFINER` 例程现在会被识别为
  多行例程。
- PostgreSQL `LANGUAGE SQL BEGIN ATOMIC ... END` 的多语句函数/过程不再被拆分。
- SQLite `CREATE TRIGGER ... BEGIN ... END`（含多动作触发器和 TEMP 触发器）
  现在按一个语句处理。
- `SqlFormatter` 的运算符加空格逻辑不再把 `a = -1` 拆成 `a =- 1`：
  正负号作为一元符号时保持与数字紧邻。
- Informix/GBase 以 `LANGUAGE C/JAVA;` 结尾、省略 `END PROCEDURE` 的外部例程
  现在会被识别为完整语句，不再与后续语句合并。
- Informix/GBase 的 `CREATE DBA PROCEDURE/FUNCTION`（含块名提取）现在被识别为
  多行例程。
- `SqlParserUtil.lowerSql` 的小写化没有还原注释占位符，带注释的 SQL 会被
  留下 `__PLACEHOLDER_comment_n__`；已先还原注释占位符再还原普通占位符。
- `SqlContextAnalyzer` 在未闭合字符串或注释中仍返回可补全状态；增加前向扫描，
  光标位于字符串或注释内时禁用补全。
- `KingbaseRemoteProvider.isPackageCompatible` 的架构匹配：ARM 安装包命名同时
  带有 `Lin64` 与 `aarch64`（如 `KingbaseES_..._Lin64_aarch64_install.iso`），
  原逻辑先匹配 `lin64` 会在 ARM 主机上把合法的 ARM 包误判为 x86 而拒绝；已改为
  ARM 标记（`aarch64`/`arm64`/`linuxarm`）优先判定。
- `TypeMapperTest` 两个既有用例的期望与代码不符（`NOT NULL` 与
  `DEFAULT`/IDENTITY 子句顺序）：代码侧顺序是 Oracle ORA-00922 的刻意修复，
  已更新测试期望为 `DEFAULT ... NOT NULL` /
  `GENERATED ... AS IDENTITY NOT NULL`。
