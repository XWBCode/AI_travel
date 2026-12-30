package com.aitravel.modules.governance.mapper;

import com.aitravel.modules.governance.entity.CommunityAdminState;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface CommunityAdminStateMapper {

    @Select("SELECT * FROM t_community_admin_state WHERE id = 1")
    CommunityAdminState selectState();

    @Select("SELECT * FROM t_community_admin_state WHERE id = 1 FOR UPDATE")
    CommunityAdminState lockState();

    @Update("UPDATE t_community_admin_state SET phase = #{phase}, primary_admin_id = #{primaryAdminId}, " +
            "secondary_admin_id = #{secondaryAdminId}, closed_at = #{closedAt}, update_time = NOW() WHERE id = 1")
    int updateState(@Param("phase") String phase,
                    @Param("primaryAdminId") Long primaryAdminId,
                    @Param("secondaryAdminId") Long secondaryAdminId,
                    @Param("closedAt") java.time.LocalDateTime closedAt);
}
