-- ============================================================
-- dbboys MySQL 全对象 SQL 测试（单文件）
-- 覆盖：表（父表/全类型表/日志表/额外表）、视图（过滤/多表连接）、
-- 独立索引（普通/复合/唯一）、函数、存储过程（IN/OUT/INOUT）、
-- 触发器（INSERT/UPDATE/DELETE、BEFORE/AFTER、NEW/OLD 引用）。
-- 数据类型：TINYINT/SMALLINT/MEDIUMINT/INT/BIGINT 及 UNSIGNED、
-- FLOAT/DOUBLE、DECIMAL/NUMERIC（含整数标度与大精度）、BIT(1)/BIT(8)、
-- BOOLEAN、CHAR/VARCHAR、BINARY/VARBINARY、TINY/MEDIUM/LONG TEXT 与 BLOB、
-- ENUM/SET、DATE/TIME/TIME(6)/DATETIME/DATETIME(6)/TIMESTAMP/TIMESTAMP(6)、
-- YEAR、JSON、自增主键、ON UPDATE、STORED/VIRTUAL 生成列、
-- 常量/表达式/CURRENT_TIMESTAMP 默认值、UNIQUE/多 CHECK/外键级联、
-- 表选项（ENGINE/CHARSET/COLLATE/COMMENT）、列注释。
-- 函数/过程/触发器均为单语句体，行尾 ';' 即结束，无需 DELIMITER。
-- ============================================================

-- 外键父表（自增主键）
CREATE TABLE test_parent (
  id INT PRIMARY KEY AUTO_INCREMENT,
  p_name VARCHAR(32) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT '外键父表';

-- 全类型+默认值+约束测试表
CREATE TABLE test_all_type (
  id BIGINT AUTO_INCREMENT COMMENT '主键自增',
  t_tinyint TINYINT NOT NULL DEFAULT 0 COMMENT 'tinyint -128~127',
  t_utinyint TINYINT UNSIGNED DEFAULT 255 COMMENT '无符号tinyint',
  t_smallint SMALLINT DEFAULT 32767,
  t_usmallint SMALLINT UNSIGNED DEFAULT 65535,
  t_mediumint MEDIUMINT DEFAULT 8388607,
  t_umediumint MEDIUMINT UNSIGNED DEFAULT 16777215,
  t_int INT DEFAULT 1000,
  t_uint INT UNSIGNED DEFAULT 4294967295,
  t_bigint BIGINT DEFAULT 9223372036854775807,
  t_ubigint BIGINT UNSIGNED DEFAULT 18446744073709551615,
  t_float FLOAT DEFAULT 3.14,
  t_double DOUBLE DEFAULT 2.71828,
  t_decimal DECIMAL(18,4) DEFAULT 99999.9999 COMMENT '定点小数',
  t_decimal_s0 DECIMAL(10) DEFAULT 12345,
  t_decimal_large DECIMAL(30,8) DEFAULT 123456.78901234,
  t_numeric NUMERIC(12,3) DEFAULT 123.456,
  t_bit1 BIT(1) DEFAULT b'1',
  t_bit8 BIT(8),
  t_boolean BOOLEAN DEFAULT TRUE COMMENT '布尔，底层是tinyint(1)',
  t_char CHAR(10) DEFAULT 'abc' COMMENT '定长字符',
  t_char1 CHAR(1) DEFAULT 'x',
  t_varchar VARCHAR(64) NOT NULL DEFAULT '' COMMENT '变长字符，空串默认值',
  t_varchar255 VARCHAR(255),
  t_binary BINARY(8) DEFAULT 'bin1',
  t_varbinary VARBINARY(32),
  t_tinytext TINYTEXT,
  t_text TEXT COMMENT '大文本',
  t_mediumtext MEDIUMTEXT,
  t_longtext LONGTEXT,
  t_tinyblob TINYBLOB,
  t_blob BLOB,
  t_mediumblob MEDIUMBLOB,
  t_longblob LONGBLOB,
  t_enum ENUM('small','medium','large') DEFAULT 'medium',
  t_set SET('read','write','exec') DEFAULT 'read',
  t_date DATE DEFAULT (CURDATE()),
  t_time TIME DEFAULT (CURTIME()),
  t_time6 TIME(6) DEFAULT '10:20:30.123456',
  t_datetime DATETIME DEFAULT (CURRENT_TIMESTAMP),
  t_datetime_ntz DATETIME(3) DEFAULT NOW(3),
  t_datetime6 DATETIME(6) DEFAULT '2024-05-20 10:20:30.123456',
  t_timestamp TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  t_timestamp6 TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP(6),
  t_year YEAR DEFAULT 2026,
  t_json JSON DEFAULT ('{"name":"test"}'),
  unique_code VARCHAR(32) UNIQUE NOT NULL,
  parent_id INT NULL,
  CHECK (t_decimal >= 0),
  CHECK (t_tinyint BETWEEN -128 AND 127),
  CHECK (unique_code <> ''),
  FOREIGN KEY (parent_id) REFERENCES test_parent(id)
    ON DELETE SET NULL
    ON UPDATE CASCADE,
  t_sum INT GENERATED ALWAYS AS (t_int + t_smallint) STORED,
  t_upper_name VARCHAR(64) GENERATED ALWAYS AS (UPPER(t_varchar)) VIRTUAL,
  create_at DATETIME DEFAULT (CURRENT_TIMESTAMP) COMMENT '创建时间',
  PRIMARY KEY (id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_unicode_ci
  COMMENT 'MySQL 全类型+默认值+约束测试表';

-- 触发器日志表
CREATE TABLE test_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  msg VARCHAR(128)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT '触发器日志表';

-- 视图（带过滤条件）
CREATE VIEW test_view AS
SELECT t.id, t.unique_code, t.t_varchar, t.t_decimal
FROM test_all_type t
WHERE t.t_decimal >= 0;

-- 函数（单语句 RETURN）
CREATE FUNCTION test_func(p_code VARCHAR(32)) RETURNS INT DETERMINISTIC
RETURN LENGTH(p_code);

-- 存储过程（OUT 参数，SELECT INTO 单语句体）
CREATE PROCEDURE test_proc(OUT p_count INT)
SELECT COUNT(*) INTO p_count FROM test_all_type;

-- 触发器（AFTER INSERT，NEW 引用写日志）
CREATE TRIGGER test_trg AFTER INSERT ON test_parent
FOR EACH ROW INSERT INTO test_log(msg) VALUES (NEW.p_name);

-- ============================================================
-- 扩充对象：额外表、更多索引/视图/函数/过程/触发器与测试数据
-- ============================================================

-- 额外表（外键引用父表）
CREATE TABLE test_extra (
  id INT PRIMARY KEY AUTO_INCREMENT,
  parent_id INT NULL,
  note VARCHAR(64),
  amount DECIMAL(10,2) DEFAULT 0,
  FOREIGN KEY (parent_id) REFERENCES test_parent(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT '额外表';

-- 追加索引（普通 + 复合索引；外键列与唯一约束已有索引）
CREATE INDEX idx_test_all_type_varchar ON test_all_type(t_varchar);
CREATE INDEX idx_test_extra_parent ON test_extra(parent_id);
CREATE INDEX idx_test_all_type_comp ON test_all_type(t_int, t_decimal);

-- 追加视图（过滤视图 + 多表内连接视图）
CREATE VIEW test_view_2 AS
SELECT id, p_name FROM test_parent WHERE id > 1;
CREATE VIEW test_view_3 AS
SELECT id, note, amount FROM test_extra WHERE amount >= 10;
CREATE VIEW test_view_join AS
SELECT e.id, e.note, p.p_name FROM test_extra e
JOIN test_parent p ON e.parent_id = p.id;

-- 追加函数（参数类型多样）
CREATE FUNCTION test_func_2(p_a INT, p_b INT) RETURNS INT DETERMINISTIC
RETURN p_a + p_b;
CREATE FUNCTION test_func_3(p_text VARCHAR(64)) RETURNS INT DETERMINISTIC
RETURN LENGTH(p_text);
CREATE FUNCTION test_func_dec(p_v DECIMAL(12,3)) RETURNS DECIMAL(14,3) DETERMINISTIC
RETURN p_v * 2;

-- 追加存储过程（IN/OUT/INOUT 参数组合）
CREATE PROCEDURE test_proc_2()
INSERT INTO test_log(msg) VALUES ('proc_2');
CREATE PROCEDURE test_proc_3(IN p_code VARCHAR(32), OUT p_cnt INT)
SELECT COUNT(*) INTO p_cnt FROM test_all_type WHERE unique_code = p_code;
CREATE PROCEDURE test_proc_io(INOUT p_val INT)
SET p_val = p_val + 1;

-- 追加触发器（覆盖 AFTER UPDATE/DELETE、OLD 引用与 BEFORE UPDATE）
CREATE TRIGGER test_trg_2 AFTER INSERT ON test_all_type
FOR EACH ROW INSERT INTO test_log(msg) VALUES (NEW.unique_code);
CREATE TRIGGER test_trg_3 AFTER INSERT ON test_extra
FOR EACH ROW INSERT INTO test_log(msg) VALUES (NEW.note);
CREATE TRIGGER test_trg_upd AFTER UPDATE ON test_extra
FOR EACH ROW INSERT INTO test_log(msg) VALUES (OLD.note);
CREATE TRIGGER test_trg_del AFTER DELETE ON test_extra
FOR EACH ROW INSERT INTO test_log(msg) VALUES (OLD.note);
CREATE TRIGGER test_trg_bu BEFORE UPDATE ON test_all_type
FOR EACH ROW SET NEW.t_varchar = LEFT(NEW.t_varchar, 64);

-- 测试数据（保留基础行，补充新增类型非空值行）
INSERT INTO test_parent(id, p_name) VALUES (1, 'parent-a'), (2, 'parent-b'), (3, 'parent-c');
INSERT INTO test_all_type(unique_code, t_varchar, parent_id, t_decimal, t_int) VALUES
  ('code-a', 'hello', 1, 12.5, 10),
  ('code-b', 'world', 2, 20.0, 20),
  ('code-c', 'gbase', 3, 30.25, 30);
INSERT INTO test_extra(parent_id, note, amount) VALUES
  (1, 'extra-a', 10.5), (2, 'extra-b', 20.0);

INSERT INTO test_all_type (unique_code, t_varchar, parent_id, t_decimal, t_int,
  t_bit1, t_bit8, t_enum, t_set, t_time6, t_datetime6, t_timestamp6, t_varchar255,
  t_varbinary, t_text, t_tinytext, t_mediumtext, t_longtext,
  t_tinyblob, t_blob, t_mediumblob, t_longblob, t_json) VALUES
  ('type-01', 'enum-set-a', 1, 101.25, 11,
   b'1', b'10101010', 'small', 'read', '01:02:03.123456', '2024-01-15 08:09:10.123456',
   '2024-01-15 08:09:10.123456', 'varchar-255-sample', X'0102FF', 'text body', 'tiny',
   'medium text body', 'long text body', X'ABCD', X'001122', X'A1B2C3', X'DEADBEEF',
   '{"tag":"enum-set","n":1}'),
  ('type-02', 'enum-set-b', 2, 202.50, 22,
   b'0', b'11110000', 'large', 'read,write,exec', '23:59:59.999999', '2024-12-31 23:59:59.123456',
   '2024-12-31 23:59:59.123456', 'second varchar255 value', X'CAFE00', 'text body 2', 'tiny2',
   'medium text body 2', 'long text body 2', X'1122', X'FFEEDD', X'112233', X'CAFEBABE',
   '{"tag":"set","n":2}');
