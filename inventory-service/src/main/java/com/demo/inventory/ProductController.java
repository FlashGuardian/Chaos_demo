package com.demo.inventory;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/products")
public class ProductController {

    private final JdbcTemplate jdbc;

    public ProductController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return jdbc.queryForList("SELECT sku, name, price, stock FROM products ORDER BY sku");
    }

    @GetMapping("/{sku}")
    public Map<String, Object> get(@PathVariable String sku) {
        List<Map<String, Object>> rows =
                jdbc.queryForList("SELECT sku, name, price, stock FROM products WHERE sku = ?", sku);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SKU not found");
        }
        return rows.get(0);
    }
}
