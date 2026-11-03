package com.yuanyuan.common.csv;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** CSV 转义与防公式注入（iteration-4 #336）。 */
class CsvTest {

    @Test
    void escapesQuotesCommasAndFormulaPrefixes() {
        Csv csv = new Csv()
                .header("a", "b")
                .row("x,y", "say \"hi\"")
                .row("=SUM(A1)", "-12.50")
                .row("@cmd", "-x");
        assertThat(csv.rows()).isEqualTo(3);
        assertThat(csv.content()).isEqualTo("a,b\r\n\"x,y\",\"say \"\"hi\"\"\"\r\n'=SUM(A1),-12.50\r\n'@cmd,'-x\r\n");
        assertThat(Csv.sha256("")).hasSize(64);
    }
}
