package com.ledgeriq.web;

import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import com.ledgeriq.security.AuthFilter;

/** Small helpers shared by services and controllers. */
public final class Db {

    private Db() {}

    public static long userId(HttpServletRequest request) {
        Object id = request.getAttribute(AuthFilter.USER_ID);
        if (id == null) throw new ApiException(401, "Not signed in");
        return (Long) id;
    }

    public static LocalDate date(ResultSet rs, String col) throws SQLException {
        return rs.getObject(col, LocalDate.class);
    }

    public static OffsetDateTime ts(ResultSet rs, String col) throws SQLException {
        return rs.getObject(col, OffsetDateTime.class);
    }

    public static Long nullableLong(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    /** Money as sent to the client: 2 decimals. */
    public static BigDecimal money(BigDecimal v) {
        return v == null ? null : v.setScale(2, RoundingMode.HALF_UP);
    }

    public static BigDecimal money(ResultSet rs, String col) throws SQLException {
        return money(rs.getBigDecimal(col));
    }

    public static BigDecimal orZero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
