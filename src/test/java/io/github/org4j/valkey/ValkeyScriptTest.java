package io.github.org4j.valkey;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;

class ValkeyScriptTest {

  @Test
  void createsScriptFromString() {
    ValkeyScript<String> script = ValkeyScript.of("return redis.call('ping')", String.class);
    assertThat(script.target()).isNotNull();
    assertThat(script.target().getResultType()).isEqualTo(String.class);
  }

  @Test
  void createsScriptFromResource() {
    ValkeyScript<Long> script =
        ValkeyScript.of(new ByteArrayResource("return 1".getBytes()), Long.class);
    assertThat(script.target()).isNotNull();
    assertThat(script.target().getResultType()).isEqualTo(Long.class);
  }

  @Test
  @SuppressWarnings("unchecked")
  void createsScriptFromClassPath() {
    ValkeyScript<List<String>> script =
        ValkeyScript.ofClassPath(
            "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports",
            (Class<List<String>>) (Class<?>) List.class);
    assertThat(script.target()).isNotNull();
    assertThat(script.target().getResultType()).isEqualTo(List.class);
  }
}
