package com.xhs.aftersales.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xhs.aftersales.domain.entity.ApprovalTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface ApprovalTaskMapper extends BaseMapper<ApprovalTask> {

    @Select("SELECT * FROM approval_task WHERE status = #{status} AND expire_time <= #{now} ORDER BY approval_id ASC LIMIT #{limit}")
    List<ApprovalTask> selectExpiredPendingApprovals(
            @Param("status") String status,
            @Param("now") LocalDateTime now,
            @Param("limit") int limit
    );
}
