package com.aitravel.modules.governance.mapper;

import com.aitravel.modules.governance.entity.BootstrapAttempt;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface BootstrapAttemptMapper {

    @Select("SELECT * FROM t_bootstrap_attempt WHERE bucket = #{bucket}")
    BootstrapAttempt selectBucket(@Param("bucket") String bucket);

    @Insert("INSERT IGNORE INTO t_bootstrap_attempt (bucket, window_start, fail_count, locked_until) " +
            "VALUES (#{bucket}, NOW(), 0, NULL)")
    int ensureBucket(@Param("bucket") String bucket);

    @Select("SELECT * FROM t_bootstrap_attempt WHERE bucket = #{bucket} FOR UPDATE")
    BootstrapAttempt lockBucket(@Param("bucket") String bucket);

    @Update("UPDATE t_bootstrap_attempt SET window_start = #{windowStart}, fail_count = #{failCount}, " +
            "locked_until = #{lockedUntil}, updated_at = NOW() WHERE bucket = #{bucket}")
    int updateBucket(BootstrapAttempt attempt);

    @Delete("DELETE FROM t_bootstrap_attempt WHERE updated_at < DATE_SUB(NOW(), INTERVAL 1 DAY)")
    int deleteOld();
}
