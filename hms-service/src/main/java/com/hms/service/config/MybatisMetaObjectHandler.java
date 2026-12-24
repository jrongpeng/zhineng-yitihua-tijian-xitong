package com.hms.service.config;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * MyBatis-Plus 审计字段自动填充：createTime / updateTime / createBy / updateBy。
 * 仅对标注了 @TableField(fill = ...) 的实体字段生效，不影响既有实体。
 *
 * @author hms
 */
@Component
public class MybatisMetaObjectHandler implements MetaObjectHandler {

    @Override
    public void insertFill(MetaObject metaObject) {
        LocalDateTime now = LocalDateTime.now();
        this.strictInsertFill(metaObject, "createTime", LocalDateTime.class, now);
        this.strictInsertFill(metaObject, "updateTime", LocalDateTime.class, now);
        String user = currentUser();
        if (user != null) {
            this.strictInsertFill(metaObject, "createBy", String.class, user);
            this.strictInsertFill(metaObject, "updateBy", String.class, user);
        }
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        this.strictUpdateFill(metaObject, "updateTime", LocalDateTime.class, LocalDateTime.now());
        String user = currentUser();
        if (user != null) {
            this.strictUpdateFill(metaObject, "updateBy", String.class, user);
        }
    }

    private String currentUser() {
        LoginUser user = LoginUserContext.get();
        if (user == null) {
            return null;
        }
        if (user.getUsername() != null && !user.getUsername().trim().isEmpty()) {
            return user.getUsername();
        }
        return user.getUserId() == null ? null : String.valueOf(user.getUserId());
    }
}
