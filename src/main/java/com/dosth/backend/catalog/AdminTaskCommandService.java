package com.dosth.backend.catalog;

import com.dosth.backend.common.exception.ApiException;
import com.dosth.backend.service.AdminAuditLogService;
import java.sql.SQLException;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminTaskCommandService {
    private final JdbcTemplate db; private final AdminAuditLogService audit;
    public AdminTaskCommandService(JdbcTemplate db,AdminAuditLogService audit) { this.db=db;this.audit=audit; }

    private void lockParent(long id) {
        if (db.queryForList("SELECT id FROM categories WHERE id=? FOR UPDATE",Long.class,id).isEmpty())
            throw new ApiException(HttpStatus.NOT_FOUND,"CATEGORY_NOT_FOUND","Category not found");
    }
    private String name(String value) {
        if(value==null||value.isBlank()||value.strip().length()>150)throw invalid("Task name must contain 1 to 150 characters");
        return value.strip();
    }
    private String description(String value) {
        if(value!=null&&value.length()>4000)throw invalid("Task description exceeds 4000 characters");
        return value==null||value.isBlank()?null:value.strip();
    }
    private int order(Integer value,int fallback) {
        if(value!=null&&value<0)throw invalid("displayOrder must be nonnegative");
        return value==null?fallback:value;
    }
    private ApiException invalid(String message) { return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_ERROR",message); }
    private CatalogTaskResponse read(long parent,long task) {
        return db.query("SELECT id,category_id,name,description,active,image_sha256,display_order FROM tasks WHERE id=? AND category_id=?",
                (row,n)->CatalogTaskResponse.from(row),task,parent).stream().findFirst()
                .orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"TASK_NOT_FOUND","Task not found in category"));
    }
    private RuntimeException conflict(DataIntegrityViolationException error) {
        if(error.getMostSpecificCause() instanceof SQLException sql && "23505".equals(sql.getSQLState()))
            return new ApiException(HttpStatus.CONFLICT,"TASK_NAME_TAKEN","Task name already exists in this category");
        return error;
    }

    @Transactional public CatalogTaskResponse create(long admin,long parent,AdminTaskRequests.Create request) {
        lockParent(parent);
        String name=name(request.name());String description=description(request.description());int order=order(request.displayOrder(),0);
        boolean active=Boolean.TRUE.equals(request.active());
        long id;
        try { id=db.queryForObject("INSERT INTO tasks(category_id,name,description,active,display_order) VALUES (?,?,?,?,?) RETURNING id",Long.class,parent,name,description,active,order); }
        catch(DataIntegrityViolationException error) { throw conflict(error); }
        var result=read(parent,id);
        audit.logAction(admin,"TASK_CREATED","tasks",id,Map.of("categoryId",parent,"task",result));
        return result;
    }

    @Transactional public CatalogTaskResponse update(long admin,long parent,long id,AdminTaskRequests.Update request) {
        if(!request.hasUpdates())throw invalid("At least one task field must be provided");
        lockParent(parent);
        var before=read(parent,id);
        String name=request.name()==null?before.name():name(request.name());
        String description=request.description()==null?before.description():description(request.description());
        boolean active=request.active()==null?before.active():request.active();int order=order(request.displayOrder(),before.displayOrder());
        try { db.update("UPDATE tasks SET name=?,description=?,active=?,display_order=? WHERE id=? AND category_id=?",name,description,active,order,id,parent); }
        catch(DataIntegrityViolationException error) { throw conflict(error); }
        var after=read(parent,id);
        audit.logAction(admin,"TASK_UPDATED","tasks",id,Map.of("categoryId",parent,"before",before,"after",after));
        return after;
    }
}
