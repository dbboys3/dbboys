-- ============================================================
-- dbboys GBase 8S 全对象 SQL 测试（单文件）
-- 覆盖：表（父表/全类型表/日志表）、索引、序列、同义词、视图、触发器、
-- SPL 函数、SPL 存储过程，以及 MySQL 模式表与 Oracle 模式函数。
-- 用法：SERIAL、SMALLINT/INTEGER/BIGINT、DECIMAL(p,s)、FLOAT/SMALLFLOAT、
-- MONEY、CHAR/VARCHAR/LVARCHAR/NCHAR/NVARCHAR、DATE、DATETIME YEAR TO SECOND、
-- BOOLEAN、TEXT/BYTE、常量/TODAY/CURRENT 默认值、无名 PK/UNIQUE/CHECK/FK、
-- INSERT ON 触发器 REFERENCING NEW、SPL DEFINE/SELECT INTO/RETURN、
-- 三种 SQLMODE 切换（GBase/MySQL/Oracle）。
-- SPL 例程以 END FUNCTION;/END PROCEDURE; 行结束；
-- Oracle 模式对象以单独一行 '/' 结束；其余语句行尾 ';' 即结束。
-- 注意：此 GBase 8S 版本不支持 AFTER INSERT 触发器，用 INSERT ON 形式；
-- 外键列 parent_id 已被 FK 自动索引占用，独立索引建在 t_varchar 上。
-- ============================================================

-- 外键父表
CREATE TABLE test_parent (
  id SERIAL,
  p_name VARCHAR(32) NOT NULL,
  PRIMARY KEY (id)
);

-- GBase 8S 全类型+默认值+约束测试表
CREATE TABLE test_all_type (
  id SERIAL,
  t_smallint SMALLINT DEFAULT 32767,
  t_integer INTEGER DEFAULT 1000,
  t_bigint BIGINT DEFAULT 9223372036854775807,
  t_decimal DECIMAL(18,4) DEFAULT 99999.9999,
  t_float FLOAT DEFAULT 3.14,
  t_smallfloat SMALLFLOAT DEFAULT 2.71828,
  t_money MONEY DEFAULT 12.34,
  t_char CHAR(10) DEFAULT 'abc',
  t_varchar VARCHAR(64) NOT NULL DEFAULT 'def',
  t_lvarchar LVARCHAR(64),
  t_nchar NCHAR(10),
  t_nvarchar NVARCHAR(64),
  t_date DATE DEFAULT TODAY,
  t_datetime DATETIME YEAR TO SECOND DEFAULT CURRENT YEAR TO SECOND,
  t_boolean BOOLEAN DEFAULT 't',
  t_text TEXT,
  t_byte BYTE,
  unique_code VARCHAR(32) NOT NULL,
  parent_id INTEGER,
  create_at DATETIME YEAR TO SECOND DEFAULT CURRENT YEAR TO SECOND,
  PRIMARY KEY (id),
  UNIQUE (unique_code),
  CHECK (t_decimal >= 0),
  FOREIGN KEY (parent_id) REFERENCES test_parent(id)
);

-- 触发器日志表
CREATE TABLE test_log (
  id INTEGER,
  msg VARCHAR(128)
);

-- 独立索引（t_varchar 列；FK 自动索引已占用 parent_id）
CREATE INDEX idx_test_all_type_varchar ON test_all_type(t_varchar);

-- 序列
CREATE SEQUENCE test_seq INCREMENT BY 5 START WITH 100 MAXVALUE 999999 MINVALUE 1 NOCYCLE CACHE 20;

-- 同义词
CREATE SYNONYM test_syn FOR test_all_type;

-- 视图
CREATE VIEW test_view AS
SELECT id, unique_code, t_varchar, t_decimal
FROM test_all_type
WHERE t_decimal >= 0;

-- SPL 函数（DEFINE/SELECT INTO/RETURN）
CREATE FUNCTION test_func(p_code VARCHAR(32)) RETURNING INT;
  DEFINE v_cnt INT;
  SELECT COUNT(*) INTO v_cnt FROM test_all_type WHERE unique_code = p_code;
  RETURN v_cnt;
END FUNCTION;

-- SPL 存储过程（写日志一行）
CREATE PROCEDURE test_proc();
  DEFINE v_cnt INT;
  SELECT COUNT(*) INTO v_cnt FROM test_all_type;
  INSERT INTO test_log(id, msg) VALUES (v_cnt, 'proc_call');
END PROCEDURE;

-- 触发器（INSERT ON + REFERENCING NEW；此版本不支持 AFTER INSERT）
CREATE TRIGGER test_trg INSERT ON test_parent
REFERENCING NEW AS n
FOR EACH ROW (
  INSERT INTO test_log(id, msg) VALUES (n.id, n.p_name)
);

-- ============================================================
-- MySQL 模式对象：反引号标识、AUTO_INCREMENT
-- ============================================================
SET ENVIRONMENT SQLMODE 'MySQL';

CREATE TABLE `test_mysql_tab` (
  id INT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(32) NOT NULL DEFAULT 'm',
  amount DECIMAL(10,2) DEFAULT 1.50,
  created DATETIME DEFAULT CURRENT_TIMESTAMP
) COMMENT='MySQL 模式表';

-- ============================================================
-- Oracle 模式对象：CREATE OR REPLACE 函数
-- ============================================================
SET ENVIRONMENT SQLMODE 'Oracle';

CREATE OR REPLACE FUNCTION fn_add(p_num1 IN NUMBER, p_num2 IN NUMBER) RETURN NUMBER IS
BEGIN
  RETURN p_num1 + p_num2;
END;
/

-- 切回 GBase 模式
SET ENVIRONMENT SQLMODE 'GBase';
