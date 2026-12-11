package com.payonce.security;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/admin")
public class AdminController {
    private final JdbcTemplate jdbc;

    public AdminController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/overview")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> overview() {
        Integer merchants = jdbc.queryForObject("SELECT COUNT(*) FROM merchants", Integer.class);
        Integer orders = jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        Integer openFindings = jdbc.queryForObject(
                "SELECT COUNT(*) FROM financial_reconciliation_findings WHERE status IN ('OPEN', 'RECOVERING', 'MANUAL_REVIEW')",
                Integer.class);
        return Map.of(
                "merchantsCount", merchants != null ? merchants : 0,
                "ordersCount", orders != null ? orders : 0,
                "openFindingsCount", openFindings != null ? openFindings : 0);
    }
}
