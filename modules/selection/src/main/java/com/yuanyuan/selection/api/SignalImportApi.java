package com.yuanyuan.selection.api;

import java.util.List;

/**
 * 人工导入线索（平台 SPI 计划 X1 步骤 6；选品页「人工线索」：运营输入的关键词 / 链接、Agent-Reach 调研结果）。经人工来源（code {@code manual}，
 * 合规 OPERATOR_IMPORT，不参与定时调度）的导入端口解析，按 {@code dedupKey = sha256(关键词|链接)} 幂等：同一行导入两次只入一次。开放接口与 MCP
 * 入口放后（待定 X1-4）。
 */
public interface SignalImportApi {

    int MAX_ROWS = 500;

    /** 逐行导入（关键词必填，链接须是 https，备注可空）。 */
    ImportResult importSignals(long operatorId, List<ImportRow> rows);

    /** CSV 导入：每行 {@code 关键词,链接,备注}，首行可以是表头 {@code keyword,link,note}。 */
    ImportResult importCsv(long operatorId, String csv);

    record ImportRow(String keyword, String link, String note) {}

    /**
     * @param received 收到的行数
     * @param imported 新入库
     * @param duplicates 已导入过（跳过）
     * @param rejected 不可用（关键词为空、像个人信息、链接不是 https）
     */
    record ImportResult(int received, int imported, int duplicates, int rejected) {}
}
