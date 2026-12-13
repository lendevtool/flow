package me.lendev.flow.docgen.mapper;

import com.mybatisflex.core.BaseMapper;

import java.time.LocalDateTime;

import me.lendev.flow.docgen.entity.DocGenRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface DocGenRecordMapper extends BaseMapper<DocGenRecord> {
    /**
     * 清空到期的输入快照，其余历史字段继续保留。
     */
    @Update("""
        UPDATE biz_doc_generation
        SET inputJson = NULL
        WHERE id = #{id}
            AND finishedAt <= #{cutoff}
            AND inputJson IS NOT NULL
        """)
    int clearInput(@Param("id") long id, @Param("cutoff") LocalDateTime cutoff);

    /**
     * 只提交终态字段，恢复时无需读取输入正文。
     */
    @Update("""
        UPDATE biz_doc_generation
        SET status = #{status},
            finishedAt = #{finishedAt},
            errorCode = #{errorCode},
            outputDocumentId = #{outputDocumentId},
            outputVersionId = #{outputVersionId}
        WHERE id = #{id}
            AND status = 'RUNNING'
        """)
    int finish(DocGenRecord row);
}
