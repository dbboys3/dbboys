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
