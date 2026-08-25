package slime.core.policy

import java.io.File

/**
 * `policy.yaml` → 컴파일된 규칙 표 JSON.
 *
 * **왜 산출물로 내보내나.** YAML 파서(snakeyaml)는 `jvmMain`에만 있고 **그것이 맞다** —
 * 디바이스는 컴파일된 테이블만 받는다(아키텍처 §5.1). society도 같은 처지다: Node이므로
 * YAML을 읽을 수 없다.
 *
 * **society가 사본을 지니지 않는다.** 정본은 YAML 하나이고 society는 **여기서 나온
 * 산출물**을 읽는다 — `core`의 JS 라이브러리를 읽는 것과 같은 관계다.
 * 사본을 두면 **정책이 두 곳에서 갈리고**, 갈린 뒤에는 어느 쪽이 실제로 돌았는지
 * 감사에서 가릴 수 없다.
 *
 * 나오는 JSON은 [PolicyJson.parseTable]이 그대로 읽는다 — `digest`는 그 파서가
 * 보지 않으므로 남아 있어도 문제가 되지 않는다(실측으로 확인했다).
 */
object PolicyCompilerCli {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "인자: <policy.yaml> <출력.json>" }
        val compiled = PolicyCompiler.compile(File(args[0]).readText())
        val output = File(args[1])
        output.parentFile?.mkdirs()
        output.writeText(compiled.toJson())
        println("정책 표: ${compiled.table.rules.size}개 규칙 · ${compiled.table.gateVersion} · ${compiled.digest}")
    }
}
