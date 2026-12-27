-- ============================================================
-- dbboys SQL Server 全对象 SQL 测试（单文件）
-- 覆盖：表（父表/全类型表/日志表/额外表）、扩展属性注释、
-- 索引（CLUSTERED 主键/NONCLUSTERED/UNIQUE/复合）、序列、同义词、
-- 视图（过滤/连接）、内联标量函数、内联表值函数、存储过程、
-- 触发器（AFTER INSERT/UPDATE/DELETE、INSTEAD OF、inserted/deleted 伪表）、
-- 别名类型（CREATE TYPE ... FROM）、表类型（CREATE TYPE ... AS TABLE）。
-- 数据类型：IDENTITY(1,1)、tinyint/smallint/int/bigint、decimal/numeric/money/
-- smallmoney、float/real、bit、char/varchar/nchar/nvarchar、varchar(max)/
-- nvarchar(max)、binary/varbinary/varbinary(max)、date/time(3)/time(7)/
-- datetime/datetime2(3)/smalldatetime/datetimeoffset、xml、uniqueidentifier、
-- sql_variant、遗留 text/ntext（image 列为 NULL 覆盖 DDL 类型映射）。
-- T-SQL 例程以 BEGIN...END 组织；批内不使用 GO（JDBC 逐语句执行）。
-- ============================================================

-- 外键父表（IDENTITY 主键）
CREATE TABLE test_parent (
  id INT IDENTITY(1,1) PRIMARY KEY,
  p_name VARCHAR(32) NOT NULL
);

-- SQL Server 全类型+默认值+约束测试表
CREATE TABLE test_all_type (
  id BIGINT IDENTITY(1,1),
  t_tinyint TINYINT DEFAULT 255,
  t_smallint SMALLINT DEFAULT 32767,
  t_int INT DEFAULT 1000,
  t_bigint BIGINT DEFAULT 9223372036854775807,
  t_decimal DECIMAL(18,4) DEFAULT 99999.9999,
  t_numeric NUMERIC(12,3) DEFAULT 123.456,
  t_money MONEY DEFAULT 123.4500,
  t_smallmoney SMALLMONEY DEFAULT 12.34,
  t_float FLOAT DEFAULT 2.71828,
  t_real REAL DEFAULT 3.14,
  t_bit BIT DEFAULT 1,
  t_char CHAR(10) DEFAULT 'abc',
  t_varchar VARCHAR(64) NOT NULL DEFAULT 'def',
  t_nchar NCHAR(10),
  t_nvarchar NVARCHAR(64),
  t_vmax VARCHAR(MAX),
  t_nvmax NVARCHAR(MAX),
  t_text_legacy TEXT,
  t_ntext_legacy NTEXT,
  t_binary BINARY(8),
  t_varbinary VARBINARY(32),
  t_varbmax VARBINARY(MAX),
  t_image_legacy IMAGE,
  t_date DATE DEFAULT (CONVERT(date, GETDATE())),
  t_time TIME(3) DEFAULT (CONVERT(time(3), GETDATE())),
  t_time7 TIME(7) DEFAULT '10:20:30.1234567',
  t_smalldatetime SMALLDATETIME DEFAULT '2024-05-20 10:20:00',
  t_datetime DATETIME DEFAULT (GETDATE()),
  t_datetime2 DATETIME2(3) DEFAULT (GETDATE()),
  t_dtoffset DATETIMEOFFSET(3) DEFAULT '2024-05-20 10:20:30.123 +08:00',
  t_uuid UNIQUEIDENTIFIER DEFAULT 'A0EEBC99-9C0B-4EF8-BB6D-6BB9BD380A11',
  t_xml XML,
  t_variant SQL_VARIANT,
  unique_code VARCHAR(32) NOT NULL,
  parent_id INT NULL,
  create_at DATETIME DEFAULT (GETDATE()),
  CONSTRAINT pk_test_all_type PRIMARY KEY (id),
  CONSTRAINT uq_test_all_type_code UNIQUE (unique_code),
  CONSTRAINT ck_test_all_type_decimal CHECK (t_decimal >= 0),
  CONSTRAINT fk_test_all_type_parent FOREIGN KEY (parent_id)
    REFERENCES test_parent(id) ON DELETE SET NULL ON UPDATE CASCADE
);

-- 扩展属性注释（表注释 + 列注释）
EXEC sys.sp_addextendedproperty @name=N'MS_Description', @value=N'SQL Server full type fixture',
  @level0type=N'SCHEMA', @level0name=N'dbo',
  @level1type=N'TABLE', @level1name=N'test_all_type';
EXEC sys.sp_addextendedproperty @name=N'MS_Description', @value=N'business code',
  @level0type=N'SCHEMA', @level0name=N'dbo',
  @level1type=N'TABLE', @level1name=N'test_all_type',
  @level2type=N'COLUMN', @level2name=N'unique_code';

-- 触发器日志表
CREATE TABLE test_log (
  id BIGINT,
  msg VARCHAR(128)
);

-- 独立索引（NONCLUSTERED 普通 + UNIQUE + 复合）
CREATE NONCLUSTERED INDEX idx_test_all_type_parent ON test_all_type(parent_id);
CREATE UNIQUE NONCLUSTERED INDEX idx_test_all_type_code ON test_all_type(unique_code);
CREATE NONCLUSTERED INDEX idx_test_all_type_comp ON test_all_type(t_int, t_decimal);

-- 序列
CREATE SEQUENCE test_seq START WITH 100 INCREMENT BY 5 MINVALUE 1 MAXVALUE 999999 NO CYCLE CACHE 20;

-- 同义词
CREATE SYNONYM test_syn FOR test_all_type;

-- 视图（带过滤条件）
CREATE VIEW test_view AS
SELECT id, unique_code, t_varchar, t_decimal
FROM test_all_type
WHERE t_decimal >= 0;

-- 内联标量函数
CREATE FUNCTION test_func(@p_code VARCHAR(32)) RETURNS INT AS
BEGIN
  DECLARE @v_cnt INT;
  SELECT @v_cnt = COUNT(*) FROM test_all_type WHERE unique_code = @p_code;
  RETURN @v_cnt;
END;

-- 存储过程（OUTPUT 参数）
CREATE PROCEDURE test_proc @p_cnt INT OUTPUT AS
BEGIN
  SELECT @p_cnt = COUNT(*) FROM test_all_type;
END;

-- 触发器（inserted 伪表写日志）
CREATE TRIGGER test_trg ON test_parent AFTER INSERT AS
BEGIN
  INSERT INTO test_log(id, msg) SELECT id, p_name FROM inserted;
END;

-- 别名类型（FROM 基类型）
CREATE TYPE test_alias_type FROM VARCHAR(32) NOT NULL;

-- 表类型（AS TABLE，含主键）
CREATE TYPE test_table_type AS TABLE (
  code VARCHAR(32) NOT NULL,
  cnt INT,
  CONSTRAINT pk_test_table_type PRIMARY KEY (code)
);

-- ============================================================
-- 扩充对象：额外表、更多索引/序列/同义词/视图/函数/过程/触发器/类型与测试数据
-- ============================================================

-- 额外表（外键引用父表）
CREATE TABLE test_extra (
  id INT IDENTITY(1,1) PRIMARY KEY,
  parent_id INT NULL,
  note VARCHAR(64),
  amount DECIMAL(10,2) DEFAULT 0,
  CONSTRAINT fk_test_extra_parent FOREIGN KEY (parent_id) REFERENCES test_parent(id)
);

-- 追加索引
CREATE NONCLUSTERED INDEX idx_test_all_type_varchar ON test_all_type(t_varchar);
CREATE NONCLUSTERED INDEX idx_test_extra_parent ON test_extra(parent_id);

-- 追加序列（含显式序列类型 INT）
CREATE SEQUENCE test_seq_2 START WITH 1000 INCREMENT BY 2 NO CYCLE CACHE 10;
CREATE SEQUENCE test_seq_3 START WITH 5000 INCREMENT BY 10 MAXVALUE 999999 NO CYCLE;
CREATE SEQUENCE test_seq_int AS INT START WITH 1 INCREMENT BY 1 NO CYCLE CACHE 50;

-- 追加同义词
CREATE SYNONYM test_syn_2 FOR test_parent;
CREATE SYNONYM test_syn_3 FOR test_extra;

-- 追加视图（过滤视图 + 连接视图）
CREATE VIEW test_view_2 AS SELECT id, p_name FROM test_parent WHERE id > 1;
CREATE VIEW test_view_3 AS SELECT id, note, amount FROM test_extra WHERE amount >= 10;
CREATE VIEW test_view_join AS
SELECT e.id, e.note, p.p_name FROM test_extra e
JOIN test_parent p ON e.parent_id = p.id;

-- 内联表值函数（RETURNS TABLE）
CREATE FUNCTION test_tvfunc(@p_min INT) RETURNS TABLE AS
RETURN (SELECT id, unique_code FROM test_all_type WHERE id > @p_min);

-- 追加内联标量函数
CREATE FUNCTION test_func_2(@p_a INT, @p_b INT) RETURNS INT AS
BEGIN
  RETURN @p_a + @p_b;
END;
CREATE FUNCTION test_func_3(@p_text VARCHAR(64)) RETURNS INT AS
BEGIN
  RETURN LEN(@p_text);
END;

-- 追加存储过程
CREATE PROCEDURE test_proc_2 AS
BEGIN
  INSERT INTO test_log(msg) VALUES ('proc_2');
END;
CREATE PROCEDURE test_proc_3 @p_code VARCHAR(32), @p_cnt INT OUTPUT AS
BEGIN
  SELECT @p_cnt = COUNT(*) FROM test_all_type WHERE unique_code = @p_code;
END;
CREATE PROCEDURE test_proc_nv @p_text NVARCHAR(64), @p_out NVARCHAR(128) OUTPUT AS
BEGIN
  SET @p_out = N'OUT:' + @p_text;
END;

-- 追加触发器（AFTER UPDATE/DELETE、INSTEAD OF 视图插入）
CREATE TRIGGER test_trg_2 ON test_all_type AFTER INSERT AS
BEGIN
  INSERT INTO test_log(id, msg) SELECT id, unique_code FROM inserted;
END;
CREATE TRIGGER test_trg_3 ON test_extra AFTER INSERT AS
BEGIN
  INSERT INTO test_log(id, msg) SELECT id, note FROM inserted;
END;
CREATE TRIGGER test_trg_upd ON test_extra AFTER UPDATE AS
BEGIN
  INSERT INTO test_log(msg) SELECT d.note FROM deleted d;
  INSERT INTO test_log(msg) SELECT i.note FROM inserted i;
END;
CREATE TRIGGER test_trg_del ON test_extra AFTER DELETE AS
BEGIN
  INSERT INTO test_log(msg) SELECT d.note FROM deleted d;
END;
CREATE TRIGGER test_trg_view_io ON test_view INSTEAD OF INSERT AS
BEGIN
  INSERT INTO test_log(msg) VALUES ('view-instead-insert');
END;

-- 追加别名类型
CREATE TYPE test_alias_type_2 FROM INT NOT NULL;
CREATE TYPE test_alias_type_3 FROM DECIMAL(10,2) NULL;

-- 测试数据（父表 IDENTITY 自增，外键按 1/2/3 引用）
INSERT INTO test_parent(p_name) VALUES ('parent-a'), ('parent-b'), ('parent-c');
INSERT INTO test_all_type(unique_code, t_varchar, parent_id, t_decimal) VALUES
  ('code-a', 'hello', 1, 12.5), ('code-b', 'world', 2, 20.0), ('code-c', 'gbase', 3, 30.25);
INSERT INTO test_extra(parent_id, note, amount) VALUES (1, 'extra-a', 10.5), (2, 'extra-b', 20.0);

INSERT INTO test_all_type (unique_code, t_varchar, parent_id, t_decimal, t_int,
  t_nchar, t_nvarchar, t_vmax, t_nvmax, t_text_legacy, t_ntext_legacy,
  t_varbinary, t_varbmax, t_binary, t_dtoffset, t_time7, t_uuid, t_xml, t_variant) VALUES
  ('type-01', 'type-a', 1, 101.25, 11,
   N'nchar-a', N'nvarchar-a', 'varchar max body a', N'nvarchar max body a',
   'legacy text body a', N'legacy ntext body a', 0x0102FF, 0x00AABBCC, 0x1122334455667788,
   '2024-05-20 10:20:30.123 +08:00', '11:22:33.1234567',
   '11111111-2222-3333-4444-555555555555', '<root><item id="1">alpha</item></root>', 'variant-text-a'),
  ('type-02', 'type-b', 2, 202.50, 22,
   N'nchar-b', N'nvarchar-b', 'varchar max body b', N'nvarchar max body b',
   'legacy text body b', N'legacy ntext body b', 0xCAFE00, 0xFFEEDD00, 0xA1B2C3D4E5F60718,
   '2024-12-31 23:59:59.999 +05:30', '23:59:59.9999999',
   '99999999-8888-7777-6666-555555555555', '<root><item id="2">beta</item></root>', 'variant-text-b');
