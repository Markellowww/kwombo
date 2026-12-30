-- ============================================================================
-- kwombo sandbox schema — MySQL 8.x (plan ARCH-001 §6). Test-only, Testcontainers.
-- Requires MySQL >= 8.0.16 (CHECK constraints enforced). ENGINE=InnoDB everywhere.
--
-- Design decisions (documented per IT-0 task):
-- 1. Composite FK: order_items(order_id, product_id) references orders(id, product_id).
--    InnoDB requires an index on the referenced columns: the explicit
--    UNIQUE KEY uq_orders_id_product (id, product_id) serves as that target
--    (id alone stays the AUTO_INCREMENT PRIMARY KEY).
-- 2. Cycles: TWO separate pairs — cycle_a_nullable/cycle_b_nullable (both FK columns
--    nullable) and cycle_a_required/cycle_b_required (both NOT NULL; resolvable only
--    with SET FOREIGN_KEY_CHECKS=0 session switch). MySQL has no DEFERRABLE.
--    cycle_a tables are created first WITHOUT the FK back to cycle_b; the closing FK
--    is added via ALTER TABLE after cycle_b exists (MySQL cannot forward-reference).
-- 3. profiles covers a composite UNIQUE(user_id, tenant_id) and CHECK BETWEEN.
-- 4. AUTO_INCREMENT PKs and DEFAULT columns included.
-- Plain SQL, ';' separators, '-- ' comments only: executable statement-by-statement.
-- ============================================================================

CREATE TABLE categories (
    id          BIGINT NOT NULL AUTO_INCREMENT,
    name        VARCHAR(100) NOT NULL,
    description TEXT,
    created_at  TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uq_categories_name (name)
) ENGINE=InnoDB;

CREATE TABLE products (
    id          BIGINT NOT NULL AUTO_INCREMENT,
    category_id BIGINT NOT NULL,
    name        VARCHAR(200) NOT NULL,
    price       DECIMAL(10, 2) NOT NULL DEFAULT 0.00,
    active      BOOLEAN NOT NULL DEFAULT TRUE,
    PRIMARY KEY (id),
    KEY idx_products_category (category_id),
    CONSTRAINT fk_products_category FOREIGN KEY (category_id) REFERENCES categories (id),
    CONSTRAINT chk_products_price CHECK (price >= 0)
) ENGINE=InnoDB;

CREATE TABLE customers (
    id         BIGINT NOT NULL AUTO_INCREMENT,
    email      VARCHAR(255) NOT NULL,
    first_name VARCHAR(100) NOT NULL,
    last_name  VARCHAR(100) NOT NULL,
    age        INT NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_customers_email (email),
    CONSTRAINT chk_customers_age CHECK (age >= 18)
) ENGINE=InnoDB;

CREATE TABLE orders (
    id          BIGINT NOT NULL AUTO_INCREMENT,
    customer_id BIGINT NOT NULL,
    product_id  BIGINT NOT NULL,
    status      VARCHAR(10) NOT NULL DEFAULT 'NEW',
    created_at  TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uq_orders_id_product (id, product_id),
    KEY idx_orders_customer (customer_id),
    KEY idx_orders_product (product_id),
    CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES customers (id),
    CONSTRAINT fk_orders_product FOREIGN KEY (product_id) REFERENCES products (id),
    CONSTRAINT chk_orders_status CHECK (status IN ('NEW', 'DONE'))
) ENGINE=InnoDB;

CREATE TABLE order_items (
    id         BIGINT NOT NULL AUTO_INCREMENT,
    order_id   BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    quantity   INT NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    KEY idx_order_items_order_product (order_id, product_id),
    KEY idx_order_items_product (product_id),
    CONSTRAINT fk_order_items_order_product FOREIGN KEY (order_id, product_id)
        REFERENCES orders (id, product_id),
    CONSTRAINT fk_order_items_product FOREIGN KEY (product_id) REFERENCES products (id),
    CONSTRAINT chk_order_items_quantity CHECK (quantity BETWEEN 1 AND 100)
) ENGINE=InnoDB;

CREATE TABLE employees (
    id         BIGINT NOT NULL AUTO_INCREMENT,
    full_name  VARCHAR(200) NOT NULL,
    manager_id BIGINT NULL,
    PRIMARY KEY (id),
    KEY idx_employees_manager (manager_id),
    CONSTRAINT fk_employees_manager FOREIGN KEY (manager_id) REFERENCES employees (id)
) ENGINE=InnoDB;

-- Cycle pair 1: nullable FKs on both sides.
CREATE TABLE cycle_a_nullable (
    id   BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL,
    b_id BIGINT NULL,
    PRIMARY KEY (id),
    KEY idx_cycle_a_nullable_b (b_id)
) ENGINE=InnoDB;

CREATE TABLE cycle_b_nullable (
    id   BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL,
    a_id BIGINT NULL,
    PRIMARY KEY (id),
    KEY idx_cycle_b_nullable_a (a_id),
    CONSTRAINT fk_cycle_b_nullable_a FOREIGN KEY (a_id) REFERENCES cycle_a_nullable (id)
) ENGINE=InnoDB;

ALTER TABLE cycle_a_nullable
    ADD CONSTRAINT fk_cycle_a_nullable_b FOREIGN KEY (b_id) REFERENCES cycle_b_nullable (id);

-- Cycle pair 2: NOT NULL FKs on both sides (needs SET FOREIGN_KEY_CHECKS=0 to fill).
CREATE TABLE cycle_a_required (
    id   BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL,
    b_id BIGINT NOT NULL,
    PRIMARY KEY (id),
    KEY idx_cycle_a_required_b (b_id)
) ENGINE=InnoDB;

CREATE TABLE cycle_b_required (
    id   BIGINT NOT NULL AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL,
    a_id BIGINT NOT NULL,
    PRIMARY KEY (id),
    KEY idx_cycle_b_required_a (a_id),
    CONSTRAINT fk_cycle_b_required_a FOREIGN KEY (a_id) REFERENCES cycle_a_required (id)
) ENGINE=InnoDB;

ALTER TABLE cycle_a_required
    ADD CONSTRAINT fk_cycle_a_required_b FOREIGN KEY (b_id) REFERENCES cycle_b_required (id);

CREATE TABLE profiles (
    id         BIGINT NOT NULL AUTO_INCREMENT,
    user_id    BIGINT NOT NULL,
    tenant_id  BIGINT NOT NULL,
    nickname   VARCHAR(50) NOT NULL,
    score      INT NOT NULL DEFAULT 0,
    birth_date DATE NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_profiles_user_tenant (user_id, tenant_id),
    CONSTRAINT chk_profiles_score CHECK (score BETWEEN 0 AND 100)
) ENGINE=InnoDB;