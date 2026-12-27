-- ============================================================
-- dbboys SQLite 全对象 SQL 测试（单文件）
-- 覆盖：表（父表/全类型表/日志表/额外表/WITHOUT ROWID 表/STRICT 表）、
-- 索引（普通/唯一/复合）、视图（过滤/连接）、
-- 触发器（AFTER INSERT/UPDATE/DELETE、BEGIN...END 多动作、NEW/OLD 引用）。
-- 数据类型：INTEGER/INT、REAL/FLOAT/DOUBLE、NUMERIC/DECIMAL、
-- VARCHAR/CHAR/TEXT、BLOB、BOOLEAN、无声明类型（BLOB 亲和）、
-- 常量/表达式/CURRENT_TIMESTAMP 默认值、VIRTUAL 与 STORED 生成列、
-- 命名 UNIQUE、CHECK、外键级联（需 PRAGMA foreign_keys=ON 生效）。
-- SQLite 不支持序列/同义词/函数/存储过程/包/对象类型；
-- CREATE TRIGGER 的 BEGIN...END 内部含 ';'，整段为一条语句。
-- ============================================================

-- 外键父表（AUTOINCREMENT 主键）
CREATE TABLE test_parent (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  p_name TEXT NOT NULL
);

-- SQLite 全类型+默认值+约束测试表
CREATE TABLE test_all_type (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  t_integer INTEGER DEFAULT 1000,
  t_int INT DEFAULT 42,
  t_real REAL DEFAULT 3.14,
  t_float FLOAT DEFAULT 1.25,
  t_double DOUBLE DEFAULT 2.5,
  t_numeric NUMERIC(18,4) DEFAULT 99999.9999,
  t_decimal DECIMAL(10,2) DEFAULT 123.45,
  t_boolean INTEGER DEFAULT 1,
  t_bool_decl BOOLEAN DEFAULT TRUE,
  t_char TEXT DEFAULT 'abc',
  t_char_decl CHAR(20) DEFAULT 'fixed-char',
  t_varchar VARCHAR(50) DEFAULT 'varchar-val',
  t_text TEXT NOT NULL DEFAULT 'def',
  t_blob BLOB,
  t_untyped,
  t_date TEXT DEFAULT (DATE('now')),
  t_time TEXT DEFAULT (TIME('now')),
  t_datetime TEXT DEFAULT (CURRENT_TIMESTAMP),
  unique_code TEXT NOT NULL,
  parent_id INTEGER,
  t_sum INTEGER GENERATED ALWAYS AS (t_integer + 32767) STORED,
  t_vsum INTEGER GENERATED ALWAYS AS (t_int * 2) VIRTUAL,
  create_at TEXT DEFAULT (CURRENT_TIMESTAMP),
  CONSTRAINT uq_test_all_type_code UNIQUE (unique_code),
  CHECK (t_numeric >= 0),
  FOREIGN KEY (parent_id) REFERENCES test_parent(id)
    ON DELETE SET NULL ON UPDATE CASCADE
);

-- 触发器日志表
CREATE TABLE test_log (
  id INTEGER,
  msg TEXT
);

-- 独立索引（普通 + 唯一 + 复合）
CREATE INDEX idx_test_all_type_parent ON test_all_type(parent_id);
CREATE UNIQUE INDEX idx_test_all_type_code ON test_all_type(unique_code);
CREATE INDEX idx_test_all_type_comp ON test_all_type(t_integer, t_real);

-- 视图
CREATE VIEW test_view AS
SELECT id, unique_code, t_text, t_numeric
FROM test_all_type
WHERE t_numeric >= 0;

-- 触发器（BEGIN...END：NEW 引用写日志）
CREATE TRIGGER test_trg AFTER INSERT ON test_parent
BEGIN
  INSERT INTO test_log(id, msg) VALUES (NEW.id, NEW.p_name);
END;

-- ============================================================
-- 扩充对象：额外表/WITHOUT ROWID/STRICT 表、更多索引/视图/触发器与测试数据
-- ============================================================

-- 额外表（外键引用父表）
CREATE TABLE test_extra (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  parent_id INTEGER,
  note TEXT,
  amount NUMERIC(10,2) DEFAULT 0,
  FOREIGN KEY (parent_id) REFERENCES test_parent(id)
);

-- WITHOUT ROWID 表（非整型主键）
CREATE TABLE test_without_rowid (
  code TEXT PRIMARY KEY,
  label TEXT NOT NULL,
  seq INTEGER DEFAULT 0
) WITHOUT ROWID;

-- STRICT 严格类型表
CREATE TABLE test_strict_tab (
  id INTEGER PRIMARY KEY,
  code TEXT NOT NULL,
  amount REAL,
  payload BLOB
) STRICT;

-- 追加索引
CREATE INDEX idx_test_all_type_text ON test_all_type(t_text);
CREATE INDEX idx_test_extra_parent ON test_extra(parent_id);

-- 追加视图（过滤视图 + 连接视图）
CREATE VIEW test_view_2 AS SELECT id, p_name FROM test_parent WHERE id > 1;
CREATE VIEW test_view_3 AS SELECT id, note, amount FROM test_extra WHERE amount >= 10;
CREATE VIEW test_view_join AS
SELECT e.id, e.note, p.p_name FROM test_extra e
JOIN test_parent p ON e.parent_id = p.id;

-- 追加触发器（覆盖 AFTER UPDATE / AFTER DELETE / 多动作 / OLD 引用）
CREATE TRIGGER test_trg_2 AFTER INSERT ON test_all_type
BEGIN
  INSERT INTO test_log(id, msg) VALUES (NEW.id, NEW.unique_code);
END;
CREATE TRIGGER test_trg_3 AFTER INSERT ON test_extra
BEGIN
  INSERT INTO test_log(id, msg) VALUES (NEW.id, NEW.note);
END;
CREATE TRIGGER test_trg_upd AFTER UPDATE ON test_extra
BEGIN
  INSERT INTO test_log(id, msg) VALUES (OLD.id, OLD.note);
  INSERT INTO test_log(id, msg) VALUES (NEW.id, NEW.note);
END;
CREATE TRIGGER test_trg_del BEFORE DELETE ON test_parent
BEGIN
  INSERT INTO test_log(id, msg) VALUES (OLD.id, OLD.p_name);
END;

-- 测试数据
INSERT INTO test_parent(id, p_name) VALUES (1, 'parent-a'), (2, 'parent-b'), (3, 'parent-c');
INSERT INTO test_all_type(unique_code, t_text, parent_id, t_numeric) VALUES
  ('code-a', 'hello', 1, 12.5), ('code-b', 'world', 2, 20.0), ('code-c', 'gbase', 3, 30.25);
INSERT INTO test_extra(parent_id, note, amount) VALUES (1, 'extra-a', 10.5), (2, 'extra-b', 20.0);

INSERT INTO test_all_type (unique_code, t_text, parent_id, t_integer, t_int, t_real,
  t_float, t_double, t_decimal, t_bool_decl, t_char_decl, t_varchar, t_untyped, t_blob) VALUES
  ('type-01', 'affinity text 1', 1, 101, 50, 2.5, 1.5, 4.75, 11.25, 1,
   'char-one', 'varchar-one', 'untyped text value', X'0102ABCD'),
  ('type-02', 'affinity text 2', 2, 202, 60, 5.5, 2.75, 6.25, 22.75, 0,
   'char-two', 'varchar-two', 'second untyped value', X'FF00EE11');
INSERT INTO test_without_rowid(code, label, seq) VALUES ('wr-a', 'without rowid a', 1), ('wr-b', 'without rowid b', 2);
INSERT INTO test_strict_tab(id, code, amount, payload) VALUES (1, 'strict-a', 10.5, X'00FF'), (2, 'strict-b', 20.25, X'ABCD');
