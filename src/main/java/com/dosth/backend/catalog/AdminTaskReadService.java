package com.dosth.backend.catalog;

import com.dosth.backend.common.exception.ApiException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminTaskReadService {
    private final JdbcTemplate db;
    public AdminTaskReadService(JdbcTemplate db) { this.db=db; }

    @Transactional(readOnly=true)
    public List<CatalogTaskResponse> list(long categoryId) {
        if (!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM categories WHERE id=?)",Boolean.class,categoryId)))
            throw new ApiException(HttpStatus.NOT_FOUND,"CATEGORY_NOT_FOUND","Category not found");
        return db.query("SELECT id,category_id,name,description,active,image_sha256,display_order FROM tasks WHERE category_id=? ORDER BY display_order,id",
                (row,n)->CatalogTaskResponse.from(row),categoryId);
    }
}
