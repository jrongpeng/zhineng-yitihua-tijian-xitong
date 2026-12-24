package com.hms.admin.jmreport;

import jakarta.servlet.http.HttpServletRequest;
import org.jeecg.modules.jmreport.api.JmReportTokenServiceI;
import org.springframework.stereotype.Component;

import org.jeecg.modules.jmreport.desreport.model.JmPage;
import org.jeecg.modules.jmreport.common.vo.JmDictModel;
import org.jeecg.modules.jmreport.common.vo.JmSysDictModel;
import org.jeecg.modules.jmreport.common.vo.JmRoleModel;
import org.jeecg.modules.jmreport.common.vo.JmUserModel;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 本地体检系统 JimuReport 令牌/权限适配。
 *
 * <p>当前本地开发环境尚未接入 JimuReport 独立账号体系；这里固定放行报表预览、
 * 设计态解析与导出所需权限，避免 {@code /jmreport/...} 因未返回权限数组而被拦截。</p>
 */
@Component
public class HmsJimuTokenService implements JmReportTokenServiceI {

    private static final String[] PERMISSIONS = {
            "jmreport:design:parseField",
            "jmreport:design:edit",
            "jmreport:design:view",
            "jmreport:design:export"
    };

    @Override
    public String getToken(HttpServletRequest request) {
        return "hms-local";
    }

    @Override
    public String getToken() {
        return "hms-local";
    }

    @Override
    public String getUsername(String token) {
        return "hms-admin";
    }

    @Override
    public String[] getRoles(String token) {
        return new String[]{"admin"};
    }

    @Override
    public Boolean verifyToken(String token) {
        return Boolean.TRUE;
    }

    @Override
    public Map<String, Object> getUserInfo(String token) {
        Map<String, Object> info = new HashMap<>();
        info.put("username", "hms-admin");
        info.put("roles", List.of("admin"));
        info.put("permissions", List.of(PERMISSIONS));
        return info;
    }

    @Override
    public String[] getPermissions(String token) {
        return PERMISSIONS;
    }

    @Override
    public List<JmDictModel> getDictItems(String dictCode) {
        return Collections.emptyList();
    }

    @Override
    public JmPage<JmSysDictModel> getDictList(String id, String key, String dictCode, Integer pageNo, Integer pageSize) {
        JmPage<JmSysDictModel> page = new JmPage<>();
        page.setRecords(Collections.emptyList());
        page.setTotal(0);
        page.setPages(0);
        page.setPageNo(pageNo == null ? 1 : pageNo);
        page.setPageSize(pageSize == null ? 10 : pageSize);
        return page;
    }

    @Override
    public JmPage<JmRoleModel> getRoleList(String key, String roleCode, Integer pageNo, Integer pageSize) {
        JmPage<JmRoleModel> page = new JmPage<>();
        page.setRecords(Collections.emptyList());
        page.setTotal(0);
        page.setPages(0);
        page.setPageNo(pageNo == null ? 1 : pageNo);
        page.setPageSize(pageSize == null ? 10 : pageSize);
        return page;
    }

    @Override
    public JmPage<JmUserModel> getUserList(String key, String username, Integer pageNo, Integer pageSize) {
        JmPage<JmUserModel> page = new JmPage<>();
        page.setRecords(Collections.emptyList());
        page.setTotal(0);
        page.setPages(0);
        page.setPageNo(pageNo == null ? 1 : pageNo);
        page.setPageSize(pageSize == null ? 10 : pageSize);
        return page;
    }
}
