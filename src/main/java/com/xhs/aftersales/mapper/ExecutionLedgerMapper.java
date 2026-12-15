package com.xhs.aftersales.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xhs.aftersales.domain.entity.ExecutionLedger;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface ExecutionLedgerMapper extends BaseMapper<ExecutionLedger> {

    @Select("SELECT * FROM execution_ledger WHERE exec_status = #{status} AND updated_at <= #{before} ORDER BY id ASC LIMIT #{limit}")
    List<ExecutionLedger> selectStuckLedgers(
            @Param("status") String status,
            @Param("before") LocalDateTime before,
            @Param("limit") int limit
    );
}
