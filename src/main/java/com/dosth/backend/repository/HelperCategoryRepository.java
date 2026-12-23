package com.dosth.backend.repository;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
@Repository
public class HelperCategoryRepository {
    public record Category(long id,String name,boolean active) {}
    private final JdbcTemplate jdbc;
    public HelperCategoryRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public List<Category> active() {
        return jdbc.query("SELECT id,name,active FROM categories WHERE active ORDER BY name,id",
            (r,n)->new Category(r.getLong(1),r.getString(2),r.getBoolean(3)));
    }
    public List<Category> activeOrderedByDisplayOrder() {
        return jdbc.query("SELECT id,name,active FROM categories WHERE active ORDER BY display_order ASC,id ASC",
            (r,n)->new Category(r.getLong(1),r.getString(2),r.getBoolean(3)));
    }
    public List<Category> selected(long helperId) {
        return jdbc.query("""
            SELECT c.id,c.name,c.active FROM categories c JOIN helper_categories hc ON hc.category_id=c.id
            WHERE hc.helper_id=? ORDER BY c.id
            """,(r,n)->new Category(r.getLong(1),r.getString(2),r.getBoolean(3)),helperId);
    }
    public List<Long> selectedIds(long helperId) {
        return jdbc.queryForList(
            "SELECT category_id FROM helper_categories WHERE helper_id=? ORDER BY category_id ASC",
            Long.class, helperId);
    }
    public boolean lockActive(long id) {
        return !jdbc.query("SELECT id FROM categories WHERE id=? AND active FOR SHARE",
            (r,n)->r.getLong(1),id).isEmpty();
    }
    public void removeCategories(long helperId,List<Long> removedIds) {
        for(Long id:removedIds) jdbc.update("DELETE FROM helper_categories WHERE helper_id=? AND category_id=?",helperId,id);
    }
    public void addCategories(long helperId,List<Long> addedIds) {
        for(Long id:addedIds) jdbc.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",helperId,id);
    }
    public void replace(long helperId,List<Long> ids) {
        jdbc.update("DELETE FROM helper_categories WHERE helper_id=?",helperId);
        for(Long id:ids) jdbc.update("INSERT INTO helper_categories(helper_id,category_id) VALUES (?,?)",helperId,id);
    }
}
