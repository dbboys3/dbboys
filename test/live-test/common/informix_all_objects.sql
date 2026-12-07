-- ============================================================
-- dbboys Informix 全对象 SQL 测试（单文件）
-- 覆盖：表（父表/全类型表/日志表）、索引、序列、同义词、视图、触发器、
-- SPL 函数、SPL 存储过程。
-- 用法：SERIAL、SMALLINT/INTEGER/INT8、DECIMAL(p,s)、FLOAT/SMALLFLOAT、
-- MONEY、CHAR/VARCHAR/LVARCHAR/NCHAR/NVARCHAR、DATE、DATETIME YEAR TO SECOND、
-- BOOLEAN、TEXT/BYTE、常量/TODAY/CURRENT 默认值、无名 PK/UNIQUE/CHECK/FK、
-- INSERT ON 触发器 REFERENCING NEW、SPL DEFINE/SELECT INTO/RETURN。
-- SPL 例程以 END FUNCTION;/END PROCEDURE; 行结束；其余语句行尾 ';' 即结束。
-- ============================================================

-- 外键父表
CREATE TABLE test_parent (
  id SERIAL,
  p_name VARCHAR(32) NOT NULL,
  PRIMARY KEY (id)
);

-- Informix 全类型+默认值+约束测试表
CREATE TABLE test_all_type (
  id SERIAL,
  t_smallint SMALLINT DEFAULT 32767,
  t_integer INTEGER DEFAULT 1000,
  t_int8 INT8 DEFAULT 9223372036854775807,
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

-- 独立索引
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

-- SPL 函数
CREATE FUNCTION test_func(p_code VARCHAR(32)) RETURNING INT;
  DEFINE v_cnt INT;
  SELECT COUNT(*) INTO v_cnt FROM test_all_type WHERE unique_code = p_code;
  RETURN v_cnt;
END FUNCTION;

-- SPL 存储过程
CREATE PROCEDURE test_proc();
  DEFINE v_cnt INT;
  SELECT COUNT(*) INTO v_cnt FROM test_all_type;
  INSERT INTO test_log(id, msg) VALUES (v_cnt, 'proc_call');
END PROCEDURE;

-- 触发器（INSERT ON + REFERENCING NEW）
CREATE TRIGGER test_trg INSERT ON test_parent
REFERENCING NEW AS n
FOR EACH ROW (
  INSERT INTO test_log(id, msg) VALUES (n.id, n.p_name)
);
