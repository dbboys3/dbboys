-- ============================================================
-- dbboys SQLite 全对象 SQL 测试（单文件）
-- 覆盖：表（父表/全类型表/日志表）、索引、视图、触发器。
-- 用法：AUTOINCREMENT 主键、类型亲和（INTEGER/REAL/NUMERIC/TEXT/BLOB）、
-- 常量/表达式/CURRENT_TIMESTAMP 默认值、STORED 生成列、
-- 命名 UNIQUE、CHECK、外键级联规则（需 PRAGMA foreign_keys=ON 生效）、
-- BEGIN...END 多动作触发器（NEW 引用）。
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
  t_real REAL DEFAULT 3.14,
  t_numeric NUMERIC(18,4) DEFAULT 99999.9999,
  t_boolean INTEGER DEFAULT 1,
  t_char TEXT DEFAULT 'abc',
  t_text TEXT NOT NULL DEFAULT 'def',
  t_blob BLOB,
  t_date TEXT DEFAULT (DATE('now')),
  t_time TEXT DEFAULT (TIME('now')),
  t_datetime TEXT DEFAULT (CURRENT_TIMESTAMP),
  unique_code TEXT NOT NULL,
  parent_id INTEGER,
  t_sum INTEGER GENERATED ALWAYS AS (t_integer + 32767) STORED,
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

-- 独立索引（普通 + 唯一）
CREATE INDEX idx_test_all_type_parent ON test_all_type(parent_id);
CREATE UNIQUE INDEX idx_test_all_type_code ON test_all_type(unique_code);

-- 视图
CREATE VIEW test_view AS
SELECT id, unique_code, t_text, t_numeric
FROM test_all_type
WHERE t_numeric >= 0;

-- 触发器（BEGIN...END 多动作：NEW 引用写日志 + 同步计数列示例）
CREATE TRIGGER test_trg AFTER INSERT ON test_parent
BEGIN
  INSERT INTO test_log(id, msg) VALUES (NEW.id, NEW.p_name);
END;

-- ============================================================
-- 扩充对象：额外表、更多索引/视图/触发器与测试数据
-- ============================================================

-- 额外表（外键引用父表）
CREATE TABLE test_extra (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  parent_id INTEGER,
  note TEXT,
  amount NUMERIC(10,2) DEFAULT 0,
  FOREIGN KEY (parent_id) REFERENCES test_parent(id)
);

-- 追加索引
CREATE INDEX idx_test_all_type_text ON test_all_type(t_text);
CREATE INDEX idx_test_extra_parent ON test_extra(parent_id);

-- 追加视图
CREATE VIEW test_view_2 AS SELECT id, p_name FROM test_parent WHERE id > 1;
CREATE VIEW test_view_3 AS SELECT id, note, amount FROM test_extra WHERE amount >= 10;

-- 追加触发器（BEGIN...END）
CREATE TRIGGER test_trg_2 AFTER INSERT ON test_all_type
BEGIN
  INSERT INTO test_log(id, msg) VALUES (NEW.id, NEW.unique_code);
END;
CREATE TRIGGER test_trg_3 AFTER INSERT ON test_extra
BEGIN
  INSERT INTO test_log(id, msg) VALUES (NEW.id, NEW.note);
END;

-- 测试数据
INSERT INTO test_parent(id, p_name) VALUES (1, 'parent-a'), (2, 'parent-b'), (3, 'parent-c');
INSERT INTO test_all_type(unique_code, t_text, parent_id, t_numeric) VALUES
  ('code-a', 'hello', 1, 12.5), ('code-b', 'world', 2, 20.0), ('code-c', 'gbase', 3, 30.25);
INSERT INTO test_extra(parent_id, note, amount) VALUES (1, 'extra-a', 10.5), (2, 'extra-b', 20.0);
