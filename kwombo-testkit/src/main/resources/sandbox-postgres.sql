-- ============================================================================
-- kwombo sandbox schema — PostgreSQL (plan ARCH-001 §6). Test-only, Testcontainers.
--
-- Design decisions (documented per IT-0 task):
-- 1. Composite FK: order_items(order_id, product_id) references orders(id, product_id).
--    orders has PK(id) plus an explicit UNIQUE(id, product_id) so the composite FK
--    targets a composite UNIQUE key of the parent (orders also keeps FK -> customers
--    and FK product_id -> products; order_items additionally keeps a single-column
--    FK product_id -> products to exercise both FK shapes).
-- 2. Cycles: TWO separate pairs of tables —
--    cycle_a_nullable / cycle_b_nullable: both FK columns nullable (cycle resolvable
--    via deferred update / skip);
--    cycle_a_required / cycle_b_required: both FK columns NOT NULL (unresolvable
--    without DEFERRABLE constraints — both FKs are declared DEFERRABLE INITIALLY
--    IMMEDIATE so the wrapInDeferredTransaction opt-in can be tested).
-- 3. profiles covers a composite UNIQUE(user_id, tenant_id) and CHECK BETWEEN.
-- 4. SERIAL/BIGSERIAL PKs and DEFAULT columns included (categories, customers, orders).
-- Plain SQL, ';' separators, '--' comments only: executable statement-by-statement.
-- ============================================================================

CREATE TABLE categories (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(100) NOT NULL UNIQUE,
    description TEXT,
    created_at  TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE products (
    id         BIGSERIAL PRIMARY KEY,
    category_id BIGINT NOT NULL,
    name       VARCHAR(200) NOT NULL,
    price      NUMERIC(10, 2) NOT NULL DEFAULT 0.00,
    active     BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT fk_products_category FOREIGN KEY (category_id) REFERENCES categories (id),
    CONSTRAINT chk_products_price CHECK (price >= 0)
);

CREATE TABLE customers (
    id         BIGSERIAL PRIMARY KEY,
    email      VARCHAR(255) NOT NULL,
    first_name VARCHAR(100) NOT NULL,
    last_name  VARCHAR(100) NOT NULL,
    age        INTEGER NOT NULL,
    CONSTRAINT uq_customers_email UNIQUE (email),
    CONSTRAINT chk_customers_age CHECK (age >= 18)
);

CREATE TABLE orders (
    id          BIGSERIAL PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    product_id  BIGINT NOT NULL,
    status      VARCHAR(10) NOT NULL DEFAULT 'NEW',
    created_at  TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_orders_id_product UNIQUE (id, product_id),
    CONSTRAINT fk_orders_customer FOREIGN KEY (customer_id) REFERENCES customers (id),
    CONSTRAINT fk_orders_product FOREIGN KEY (product_id) REFERENCES products (id),
    CONSTRAINT chk_orders_status CHECK (status IN ('NEW', 'DONE'))
);

CREATE TABLE order_items (
    id         BIGSERIAL PRIMARY KEY,
    order_id   BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    quantity   INTEGER NOT NULL DEFAULT 1,
    CONSTRAINT fk_order_items_order_product FOREIGN KEY (order_id, product_id)
        REFERENCES orders (id, product_id),
    CONSTRAINT fk_order_items_product FOREIGN KEY (product_id) REFERENCES products (id),
    CONSTRAINT chk_order_items_quantity CHECK (quantity BETWEEN 1 AND 100)
);

CREATE TABLE employees (
    id         BIGSERIAL PRIMARY KEY,
    full_name  VARCHAR(200) NOT NULL,
    manager_id BIGINT,
    CONSTRAINT fk_employees_manager FOREIGN KEY (manager_id) REFERENCES employees (id)
);

-- Cycle pair 1: nullable FKs on both sides.
CREATE TABLE cycle_a_nullable (
    id   BIGSERIAL PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    b_id BIGINT
);

CREATE TABLE cycle_b_nullable (
    id   BIGSERIAL PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    a_id BIGINT,
    CONSTRAINT fk_cycle_b_nullable_a FOREIGN KEY (a_id) REFERENCES cycle_a_nullable (id)
);

ALTER TABLE cycle_a_nullable
    ADD CONSTRAINT fk_cycle_a_nullable_b FOREIGN KEY (b_id) REFERENCES cycle_b_nullable (id);

-- Cycle pair 2: NOT NULL FKs on both sides, DEFERRABLE for the opt-in deferred mode.
CREATE TABLE cycle_a_required (
    id   BIGSERIAL PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    b_id BIGINT NOT NULL
);

CREATE TABLE cycle_b_required (
    id   BIGSERIAL PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    a_id BIGINT NOT NULL,
    CONSTRAINT fk_cycle_b_required_a FOREIGN KEY (a_id) REFERENCES cycle_a_required (id)
        DEFERRABLE INITIALLY IMMEDIATE
);

ALTER TABLE cycle_a_required
    ADD CONSTRAINT fk_cycle_a_required_b FOREIGN KEY (b_id) REFERENCES cycle_b_required (id)
        DEFERRABLE INITIALLY IMMEDIATE;

CREATE TABLE profiles (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT NOT NULL,
    tenant_id  BIGINT NOT NULL,
    nickname   VARCHAR(50) NOT NULL,
    score      INTEGER NOT NULL DEFAULT 0,
    birth_date DATE,
    CONSTRAINT uq_profiles_user_tenant UNIQUE (user_id, tenant_id),
    CONSTRAINT chk_profiles_score CHECK (score BETWEEN 0 AND 100)
);