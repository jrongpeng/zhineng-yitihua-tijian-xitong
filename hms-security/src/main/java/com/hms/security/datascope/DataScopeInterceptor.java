package com.hms.security.datascope;

import com.hms.common.core.BizCode;
import com.hms.common.enums.DataLevel;
import com.hms.common.exception.BizException;
import com.hms.security.annotation.DataScope;
import com.hms.security.annotation.IgnoreDataScope;
import com.hms.security.context.LoginUser;
import com.hms.security.context.LoginUserContext;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.Parenthesis;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;

/**
 * 数据权限 MyBatis 拦截器：解析 SELECT SQL，按当前登录用户自动注入
 * 机构隔离、院区隔离、企业隔离条件。
 * - 注入的均为数值ID（来自登录上下文，非用户输入），通过 JSqlParser AST 生成，无 SQL 注入风险。
 * - 幂等：SQL 含标记注释时不再注入。
 * - data_level=3 直接抛越权异常；data_level=2 由 SensitiveFieldHandler 做结果层脱敏。
 * - IgnoreDataScope 注解的方法跳过。
 * - 临时授权按 start_time/end_time 判断，过期忽略（由 LoginUser 构建时过滤）。
 *
 * @author hms
 */
@Slf4j
@Intercepts({
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class})
})
public class DataScopeInterceptor implements Interceptor {

    /** 幂等标记 */
    static final String MARKER = "/*hms:ds*/";

    /** 需要做数据权限的表（白名单），避免对字典表误注入 */
    static final Set<String> SCOPED_TABLES = new HashSet<>(Arrays.asList(
            "exam_visit", "exam_report", "exam_result", "exam_positive", "exam_alert",
            "exam_order_item", "exam_appointment", "cust_archive", "fu_task", "fu_record",
            "kb_conclusion", "ent_employee", "exam_conclusion", "chronic_risk", "chronic_plan"));

    private final DataScopeProperties properties;

    /**
     * 构造拦截器。
     *
     * @param properties 配置
     */
    public DataScopeInterceptor(DataScopeProperties properties) {
        this.properties = properties;
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        if (!properties.isEnabled()) {
            return invocation.proceed();
        }
        Object[] args = invocation.getArgs();
        MappedStatement ms = (MappedStatement) args[0];
        Object parameter = args[1];
        Method mapperMethod = resolveMapperMethod(ms.getId());
        if (mapperMethod == null || mapperMethod.isAnnotationPresent(IgnoreDataScope.class)) {
            return invocation.proceed();
        }
        DataScope scope = mapperMethod.getAnnotation(DataScope.class);
        if (scope == null) {
            return invocation.proceed();
        }
        LoginUser user = LoginUserContext.get();
        if (user == null) {
            return invocation.proceed();
        }

        // 级别3：不可查看，直接拒绝并留痕
        DataLevel dataLevel = DataLevel.of(user.getDataLevel() == null ? 1 : user.getDataLevel());
        if (dataLevel == DataLevel.NONE) {
            if (properties.isLogDeny()) {
                log.warn("【越权拦截】userId={} method={}", user.getUserId(), ms.getId());
            }
            throw new BizException(BizCode.DATA_SCOPE_DENIED, "无权查看该数据");
        }

        BoundSql boundSql = ms.getBoundSql(parameter);
        String originalSql = boundSql.getSql();
        if (originalSql.contains(MARKER)) {
            return invocation.proceed();
        }

        String rewritten = injectScope(originalSql, user, scope);
        if (rewritten.equals(originalSql)) {
            return invocation.proceed();
        }
        // 通过反射替换 BoundSql.sql（MyBatis 内部字段）
        try {
            java.lang.reflect.Field sqlField = BoundSql.class.getDeclaredField("sql");
            sqlField.setAccessible(true);
            sqlField.set(boundSql, rewritten);
        } catch (ReflectiveOperationException e) {
            log.warn("SQL 改写失败，按原SQL执行: {}", e.getMessage());
        }
        return invocation.proceed();
    }

    /**
     * 向 SQL 注入数据权限条件。
     *
     * @param sql   SQL
     * @param user  登录用户
     * @param scope 注解配置
     * @return 改写后的 SQL
     */
    String injectScope(String sql, LoginUser user, DataScope scope) {
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            if (!(statement instanceof Select)) {
                return sql;
            }
            PlainSelect plain = (PlainSelect) ((Select) statement).getSelectBody();
            if (plain.getFromItem() == null) {
                return sql;
            }
            String tableName = plain.getFromItem().toString();
            String plainTable = stripAlias(tableName);
            if (!SCOPED_TABLES.contains(plainTable)) {
                return sql;
            }

            String alias = resolveAlias(plain, scope);
            String prefix = alias == null || alias.isEmpty() ? "" : alias + ".";
            Expression condition = null;
            if (user.getInstitutionId() != null) {
                condition = eq(prefix + "institution_id", user.getInstitutionId());
            }
            if (user.getCampusId() != null) {
                condition = and(condition, eq(prefix + "campus_id", user.getCampusId()));
            }
            if (user.getCompanyId() != null) {
                condition = and(condition, eq(prefix + "company_id", user.getCompanyId()));
            }
            if (condition == null) {
                return sql;
            }
            plain.setWhere(and(plain.getWhere(), condition));
            return MARKER + " " + statement.toString();
        } catch (JSQLParserException e) {
            log.debug("SQL 解析失败，跳过数据权限注入: {}", e.getMessage());
            return sql;
        }
    }

    /**
     * 解析主表别名，优先使用注解指定别名，其次使用 FROM 子句别名。
     */
    private String resolveAlias(PlainSelect plain, DataScope scope) {
        String declared = scope.deptAlias();
        if (declared != null && !declared.isEmpty() && !"d".equals(declared)) {
            return declared;
        }
        if (plain.getFromItem().getAlias() != null && plain.getFromItem().getAlias().getName() != null) {
            return plain.getFromItem().getAlias().getName();
        }
        return null;
    }

    /**
     * 构造等值条件： column = value
     */
    private Expression eq(String column, Long value) {
        EqualsTo equalsTo = new EqualsTo();
        equalsTo.setLeftExpression(new Column(column));
        equalsTo.setRightExpression(new LongValue(value));
        return equalsTo;
    }

    /**
     * 构造 IN 条件。
     */
    private Expression in(String column, Collection<Long> values) {
        ExpressionList list = new ExpressionList();
        List<Expression> items = new ArrayList<>();
        for (Long v : values) {
            items.add(new LongValue(v));
        }
        list.setExpressions(items);
        InExpression in = new InExpression();
        in.setLeftExpression(new Column(column));
        in.setRightExpression(list);
        return in;
    }

    /**
     * 组合 AND 条件。
     */
    private Expression and(Expression left, Expression right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return new AndExpression(new Parenthesis(left), right);
    }

    /**
     * 去除表名中的别名部分。
     */
    private String stripAlias(String table) {
        return table.trim().replaceAll("(?i)\\s+(as\\s+)?[a-z0-9_]+$", "");
    }

    /**
     * 根据 statementId 解析 Mapper 方法。
     */
    private Method resolveMapperMethod(String statementId) {
        int idx = statementId.lastIndexOf('.');
        if (idx <= 0) {
            return null;
        }
        try {
            Class<?> clazz = Class.forName(statementId.substring(0, idx));
            String name = statementId.substring(idx + 1);
            return Arrays.stream(clazz.getMethods())
                    .filter(m -> m.getName().equals(name) && !Modifier.isStatic(m.getModifiers()))
                    .findFirst().orElse(null);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    @Override
    public Object plugin(Object target) {
        return Plugin.wrap(target, this);
    }

    @Override
    public void setProperties(Properties properties) {
        // 无额外属性
    }
}
