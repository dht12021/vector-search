package com.vectorsearch.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 配置。
 *
 * <p>分页方言由 {@code app.db.type} 决定，切库时只改 yml 一处，
 * 不用回来改代码——分页插件按这个值生成各库自己的语法
 * （SQL Server 的 OFFSET/FETCH、MySQL 的 LIMIT、达梦的 ROWNUM 等）。</p>
 *
 * @author vector-search
 */
@Configuration
@MapperScan("com.vectorsearch.mapper")
public class MybatisPlusConfig {

    /**
     * 数据库类型，取值：sql_server / dm / mysql / postgresql / oracle。
     *
     * <p>默认 sql_server，保持现有部署行为不变。</p>
     */
    @Value("${app.db.type:sql_server}")
    private String dbType;

    /**
     * 分页插件。
     *
     * <p>必须显式指定 DbType，否则插件会按默认方言拼 SQL，
     * 在 SQL Server 上会拼出 MySQL 的 LIMIT 语法直接报错。</p>
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();

        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(resolveDbType());
        // 单页最大条数，防止前端传个 pageSize=100000 把库打挂
        pagination.setMaxLimit(500L);
        // 页码超出总页数时返回空列表，而不是回到第一页
        pagination.setOverflow(false);
        interceptor.addInnerInterceptor(pagination);

        // 防全表更新/删除：忘写 where 条件时直接抛异常
        interceptor.addInnerInterceptor(new BlockAttackInnerInterceptor());
        return interceptor;
    }

    /**
     * 把配置里的类型名映射成 MyBatis-Plus 的方言枚举。
     *
     * <p>写错或写了不支持的库时抛异常而不是静默降级：
     * 静默降级会生成错误的分页 SQL，运行时才炸，定位成本高得多。</p>
     *
     * @return 分页方言
     */
    private DbType resolveDbType() {
        String key = dbType == null ? "" : dbType.trim().toLowerCase();
        switch (key) {
            case "sql_server":
            case "sqlserver":
            case "mssql":
                return DbType.SQL_SERVER;
            case "dm":
            case "dameng":
                return DbType.DM;
            case "mysql":
                return DbType.MYSQL;
            case "postgresql":
            case "pg":
                return DbType.POSTGRE_SQL;
            case "oracle":
                return DbType.ORACLE;
            default:
                throw new IllegalStateException("不支持的数据库类型 app.db.type=" + dbType
                        + "，可选值：sql_server / dm / mysql / postgresql / oracle");
        }
    }
}
