package com.example.teashop.catalog;

import java.sql.ResultSet;
import java.sql.SQLException;

import org.springframework.jdbc.core.RowMapper;

/** The label of a tea on the shelf. Asked for each row of each query. */
class TeaLabels implements RowMapper<String> {

    @Override
    public String mapRow(ResultSet row, int number) throws SQLException {
        return row.getString("name") + " (" + row.getString("kind") + ")";
    }
}
