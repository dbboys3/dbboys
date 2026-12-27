-- ============================================================
-- dbboys Informix 全对象 SQL 测试（单文件）
-- 覆盖：表（父表/全类型表/日志表/额外表）、索引（普通/复合）、序列、同义词、
-- 视图（过滤/连接）、触发器（INSERT/UPDATE/DELETE ON + REFERENCING NEW/OLD）、
-- SPL 函数、SPL 存储过程。
-- 数据类型：SERIAL/SMALLINT/INTEGER/BIGINT/INT8、DECIMAL/NUMERIC、
-- FLOAT/SMALLFLOAT、MONEY、CHAR/VARCHAR/LVARCHAR/NCHAR/NVARCHAR、DATE、
-- DATETIME YEAR TO SECOND、DATETIME YEAR TO FRACTION(5)、BOOLEAN、
-- TEXT/BYTE/BLOB/CLOB、JSON/BSON、INTERVAL YEAR TO MONTH/INTERVAL DAY TO SECOND。
-- Informix 对象引用树不含命名行类型/包/队列/调度作业；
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
  t_bigint BIGINT DEFAULT 1234567890123,
  t_int8 INT8 DEFAULT 9223372036854775807,
  t_decimal DECIMAL(18,4) DEFAULT 99999.9999,
  t_numeric NUMERIC(12,3) DEFAULT 123.456,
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
  t_dt_frac5 DATETIME YEAR TO FRACTION(5) DEFAULT CURRENT YEAR TO FRACTION(5),
  t_iym INTERVAL YEAR TO MONTH,
  t_ids INTERVAL DAY(2) TO SECOND,
  t_boolean BOOLEAN DEFAULT 't',
  t_text TEXT,
  t_byte BYTE,
  t_blob BLOB,
  t_clob CLOB,
  t_json JSON,
  t_bson BSON,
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

-- 独立索引（普通 + 复合）
CREATE INDEX idx_test_all_type_varchar ON test_all_type(t_varchar);
CREATE INDEX idx_test_all_type_comp ON test_all_type(t_integer, t_decimal);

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

-- ============================================================
-- 扩充对象：额外表、更多索引/序列/同义词/视图/SPL 例程/触发器与测试数据
-- ============================================================

-- 额外表（外键引用父表）
CREATE TABLE test_extra (
  id SERIAL PRIMARY KEY,
  parent_id INTEGER,
  note VARCHAR(64),
  amount DECIMAL(10,2) DEFAULT 0,
  FOREIGN KEY (parent_id) REFERENCES test_parent(id)
);

-- 追加索引
CREATE INDEX idx_test_all_type_decimal ON test_all_type(t_decimal);
CREATE INDEX idx_test_extra_note ON test_extra(note);

-- 追加序列
CREATE SEQUENCE test_seq_2 INCREMENT BY 2 START WITH 1000 NOCYCLE CACHE 10;
CREATE SEQUENCE test_seq_3 INCREMENT BY 10 START WITH 5000 MAXVALUE 999999 NOCYCLE;

-- 追加同义词
CREATE SYNONYM test_syn_2 FOR test_parent;
CREATE SYNONYM test_syn_3 FOR test_extra;

-- 追加视图（过滤视图 + 连接视图）
CREATE VIEW test_view_2 AS
SELECT id, p_name FROM test_parent WHERE id > 1;
CREATE VIEW test_view_3 AS
SELECT id, note, amount FROM test_extra WHERE amount >= 10;
CREATE VIEW test_view_join AS
SELECT e.id, e.note, p.p_name FROM test_extra e
JOIN test_parent p ON e.parent_id = p.id;

-- 追加 SPL 函数
CREATE FUNCTION test_func_2(p_a INT, p_b INT) RETURNING INT;
  RETURN p_a + p_b;
END FUNCTION;
CREATE FUNCTION test_func_3(p_text VARCHAR(64)) RETURNING INT;
  RETURN LENGTH(p_text);
END FUNCTION;

-- 追加 SPL 存储过程
CREATE PROCEDURE test_proc_2();
  INSERT INTO test_log(msg) VALUES ('proc_2');
END PROCEDURE;
CREATE PROCEDURE test_proc_3(p_code VARCHAR(32));
  DEFINE v_cnt INT;
  SELECT COUNT(*) INTO v_cnt FROM test_all_type WHERE unique_code = p_code;
  INSERT INTO test_log(id, msg) VALUES (v_cnt, p_code);
END PROCEDURE;

-- 追加触发器（UPDATE ON / DELETE ON，OLD/NEW 引用）
CREATE TRIGGER test_trg_2 INSERT ON test_all_type
REFERENCING NEW AS n
FOR EACH ROW (
  INSERT INTO test_log(id, msg) VALUES (n.id, n.unique_code)
);
CREATE TRIGGER test_trg_3 INSERT ON test_extra
REFERENCING NEW AS n
FOR EACH ROW (
  INSERT INTO test_log(id, msg) VALUES (n.id, n.note)
);
CREATE TRIGGER test_trg_upd UPDATE ON test_extra
REFERENCING OLD AS o NEW AS n
FOR EACH ROW (
  INSERT INTO test_log(id, msg) VALUES (n.id, o.note)
);
CREATE TRIGGER test_trg_del DELETE ON test_parent
REFERENCING OLD AS o
FOR EACH ROW (
  INSERT INTO test_log(id, msg) VALUES (o.id, o.p_name)
);

-- 测试数据
INSERT INTO test_parent(id, p_name) VALUES (1, 'parent-a');
INSERT INTO test_parent(id, p_name) VALUES (2, 'parent-b');
INSERT INTO test_parent(id, p_name) VALUES (3, 'parent-c');
INSERT INTO test_all_type(unique_code, t_varchar, parent_id, t_decimal) VALUES ('code-a', 'hello', 1, 12.5);
INSERT INTO test_all_type(unique_code, t_varchar, parent_id, t_decimal) VALUES ('code-b', 'world', 2, 20.0);
INSERT INTO test_all_type(unique_code, t_varchar, parent_id, t_decimal) VALUES ('code-c', 'gbase', 3, 30.25);
INSERT INTO test_extra(parent_id, note, amount) VALUES (1, 'extra-a', 10.5);
INSERT INTO test_extra(parent_id, note, amount) VALUES (2, 'extra-b', 20.0);

INSERT INTO test_all_type (unique_code, t_varchar, parent_id, t_decimal, t_bigint,
  t_numeric, t_nchar, t_nvarchar, t_blob, t_clob) VALUES
  ('type-01', 'ifx-type-a', 1, 11.25, 123456789012,
   45.125, 'nchar-a', 'nvarchar-a', 'blob text a', 'clob text a');
INSERT INTO test_all_type (unique_code, t_varchar, parent_id, t_decimal, t_bigint,
  t_numeric, t_nchar, t_nvarchar, t_blob, t_clob) VALUES
  ('type-02', 'ifx-type-b', 2, 22.75, -98765432101,
   -67.875, 'nchar-b', 'nvarchar-b', 'blob text b', 'clob text b');
