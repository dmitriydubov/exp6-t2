package com.example.billing.adapter.persistence;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads rows of one table: the fixed column list is followed by the {@code FROM ... WHERE ...} part of the query.
 */
record JdbcRows<T>(JdbcClient jdbc, String columns, JdbcRepositorySupport.RowReader<T> reader) {

    Optional<T> one(String fromWhere, Map<String, Object> params) {
        return JdbcRepositorySupport.queryOptional(jdbc, "SELECT " + columns + " " + fromWhere, params, reader);
    }

    List<T> list(String fromWhere, Map<String, Object> params) {
        return JdbcRepositorySupport.queryList(jdbc, "SELECT " + columns + " " + fromWhere, params, reader);
    }
}
