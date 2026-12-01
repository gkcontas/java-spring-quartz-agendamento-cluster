package com.gkcontas.scheduling.settlement;

import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final JdbcTemplate jdbc;

    @PostMapping("/seed")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Integer> seed(@RequestParam(defaultValue = "1000") int count) {
        if (count < 1 || count > 100_000) {
            throw new IllegalArgumentException("count must be between 1 and 100000");
        }
        int inserted = jdbc.update("""
                insert into payment (amount, status)
                select round((random() * 1000 + 1)::numeric, 2), 'PENDING' from generate_series(1, ?)
                """, count);
        return Map.of("inserted", inserted);
    }

    @GetMapping("/summary")
    public Map<String, Object> summary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.putAll(jdbc.queryForMap("""
                select count(*) filter (where status = 'PENDING') as pending,
                       count(*) filter (where status = 'SETTLED') as settled,
                       coalesce(max(settle_count), 0) as max_settle_count,
                       count(*) filter (where settle_count > 1) as settled_more_than_once
                from payment
                """));
        Map<String, Long> byNode = new LinkedHashMap<>();
        jdbc.query("select settled_by, count(*) from payment where settled_by is not null group by 1 order by 1",
                rs -> {
                    byNode.put(rs.getString(1), rs.getLong(2));
                });
        summary.put("settled_by_node", byNode);
        return summary;
    }
}
