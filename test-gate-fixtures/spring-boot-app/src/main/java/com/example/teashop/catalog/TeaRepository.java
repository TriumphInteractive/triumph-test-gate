package com.example.teashop.catalog;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class TeaRepository {

    private final JdbcClient jdbc;

    public TeaRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Tea> findAll() {
        return jdbc.sql("select id, name, kind, price_cents, stock from tea order by name").query(Tea.class).list();
    }

    public List<Tea> findByKind(String kind) {
        return jdbc.sql("select id, name, kind, price_cents, stock from tea where kind = :kind order by price_cents")
                .param("kind", kind).query(Tea.class).list();
    }

    public List<String> labels() {
        return jdbc.sql("select name, kind from tea order by name").query(new TeaLabels()).list();
    }

    public Optional<Tea> findById(long id) {
        return jdbc.sql("select id, name, kind, price_cents, stock from tea where id = :id")
                .param("id", id).query(Tea.class).optional();
    }
}
