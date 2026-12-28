package com.example.back_end.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.back_end.entity.UserCategory;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserCategoryMapper extends BaseMapper<UserCategory> {

    /**
     * 单条 SQL 批量更新分类排序，将 N 次串行 UPDATE 压缩为 1 次数据库往返。
     */
    @Update("<script>"
            + "UPDATE user_category SET sort_order = CASE id "
            + "<foreach collection='ids' item='id' index='idx'>"
            + "WHEN #{id} THEN #{idx} + 1 "
            + "</foreach>"
            + "END "
            + "WHERE user_id = #{userId} AND deleted = 0 AND id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>"
            + "#{id}"
            + "</foreach>"
            + "</script>")
    int batchUpdateSortOrder(@Param("userId") Long userId, @Param("ids") List<Long> ids);
}
