package org.example.backend.system.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 班级表（表名 class）：支持按年级/班级筛选。
 *
 * <p>本 Mapper 已由原 JdbcClient 实现迁移为 MyBatis 的 Mapper 接口：
 * 方法签名保持不变，SQL 全部下沉到 resources/mapper/ClassMapper.xml，
 * Service / Controller 层的调用方式无需任何改动。</p>
 */
public interface ClassMapper {

    /** 全部班级，按年级倒序、班级名排序 */
    List<Map<String, Object>> selectAll();

    /** 所有非空年级（去重倒序） */
    List<String> selectGrades();

    /** 按班级名查 id */
    Optional<Long> selectIdByName(@Param("className") String className);

    /** 班级是否存在 */
    boolean exists(@Param("classId") Long classId);

    /** 班级名是否重复（编辑时排除自己，excludeId 为空表示新增） */
    boolean existsByName(@Param("className") String className, @Param("excludeId") Long excludeId);

    /** 新增班级 */
    void insert(@Param("className") String className, @Param("grade") String grade);

    /** 编辑班级 */
    void update(@Param("classId") Long classId,
                @Param("className") String className,
                @Param("grade") String grade);

    /** 删除班级 */
    void deleteById(@Param("classId") Long classId);

    /** 该班级下的有效账号数，用于阻止删除仍有成员的班级 */
    int countUsers(@Param("classId") Long classId);
}
