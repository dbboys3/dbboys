-- ============================================================
-- testdb.sql — GBase 8s Oracle 模式导入测试脚本
-- 目标库：testdb（由 live 测试先行创建）
-- ============================================================
SET ENVIRONMENT SQLMODE 'Oracle';

CREATE TABLE departments (
  dept_id   NUMBER(10)    PRIMARY KEY,
  dept_name VARCHAR2(64)  NOT NULL,
  location  VARCHAR2(128) DEFAULT 'HQ'
);

COMMENT ON TABLE departments IS '部门表';

CREATE TABLE employees (
  emp_id     NUMBER(10)     PRIMARY KEY,
  dept_id    NUMBER(10)     REFERENCES departments (dept_id),
  emp_name   VARCHAR2(64)   NOT NULL,
  salary     NUMBER(12, 2)  DEFAULT 0 CHECK (salary >= 0),
  hire_date  DATE           DEFAULT SYSDATE,
  bio        CLOB,
  photo      BLOB
);

COMMENT ON TABLE employees IS '员工表';
COMMENT ON COLUMN employees.salary IS '月薪';

CREATE SEQUENCE seq_emp START WITH 100 INCREMENT BY 1 NOCACHE;

CREATE UNIQUE INDEX ux_emp_name ON employees (emp_name);
CREATE INDEX ix_emp_salary ON employees (salary);

CREATE OR REPLACE VIEW v_emp_rich AS
SELECT e.emp_id, e.emp_name, e.salary, d.dept_name
FROM employees e JOIN departments d ON d.dept_id = e.dept_id
WHERE e.salary > 5000;

INSERT INTO departments (dept_id, dept_name, location) VALUES (1, 'R&D', 'Beijing');
INSERT INTO departments (dept_id, dept_name) VALUES (2, 'Sales');

INSERT INTO employees (emp_id, dept_id, emp_name, salary) VALUES (seq_emp.NEXTVAL, 1, 'alice', 8000);
INSERT INTO employees (emp_id, dept_id, emp_name, salary) VALUES (seq_emp.NEXTVAL, 1, 'bob', 4500);
INSERT INTO employees (emp_id, dept_id, emp_name, salary, bio)
VALUES (seq_emp.NEXTVAL, 2, 'carol', 9000, 'veteran seller');

CREATE OR REPLACE FUNCTION fn_bonus (p_salary IN NUMBER) RETURN NUMBER IS
BEGIN
  RETURN p_salary * 0.1;
END;
/

CREATE OR REPLACE PROCEDURE sp_raise (p_emp IN NUMBER, p_pct IN NUMBER) IS
BEGIN
  UPDATE employees SET salary = salary * (1 + p_pct / 100) WHERE emp_id = p_emp;
END;
/

CREATE OR REPLACE TRIGGER trg_emp_bi
BEFORE INSERT ON employees
FOR EACH ROW
BEGIN
  :NEW.emp_name := UPPER (:NEW.emp_name);
END;
/

CALL sp_raise (101, 10);

SELECT * FROM v_emp_rich;
SELECT fn_bonus (salary) FROM employees WHERE emp_id = 100;
