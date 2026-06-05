package br.ferro.ticket.catalog.infra.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import br.ferro.ticket.catalog.app.dto.EventoResponseDTO;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import laboratorio.GadgetPerigoso;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;
import tools.jackson.databind.jsontype.PolymorphicTypeValidator;

// Mostra por que o CacheConfig usa allowIfSubType com uma lista de pacotes. Sem Spring e sem
// Redis: o JSON "vindo do Redis" é montado na mão, como um atacante faria.
class ValidadorDeTiposTest {

  private static final String JSON_DO_ATACANTE = "{\"@class\":\"laboratorio.GadgetPerigoso\"}";

  @BeforeEach
  void zerarFlag() {
    GadgetPerigoso.EXECUTOU.set(false);
  }

  // ⚠️ DEFEITO: validador que libera qualquer classe.
  private static GenericJacksonJsonRedisSerializer serializadorSemProtecao() {
    return serializadorCom(BasicPolymorphicTypeValidator.builder().allowIfSubType("").build());
  }

  // ⚠️ DEFEITO: allowIfBaseType olha o tipo declarado, que no cache é sempre Object.
  private static GenericJacksonJsonRedisSerializer serializadorComBaseType() {
    return serializadorCom(
        BasicPolymorphicTypeValidator.builder().allowIfBaseType("br.ferro.ticket").build());
  }

  private static GenericJacksonJsonRedisSerializer serializadorCom(
      PolymorphicTypeValidator validador) {
    return GenericJacksonJsonRedisSerializer.builder()
        .enableDefaultTyping(validador)
        .writer((mapper, valor) -> mapper.writerFor(Object.class).writeValueAsBytes(valor))
        .build();
  }

  // ✅ SOLUÇÃO: o serializador real da aplicação.
  private static SerializationPair<Object> serializadorReal() {
    return new CacheConfig().defaultConfig().getValueSerializationPair();
  }

  private static ByteBuffer bytes(String json) {
    return ByteBuffer.wrap(json.getBytes(StandardCharsets.UTF_8));
  }

  private static EventoResponseDTO eventoValido() {
    return new EventoResponseDTO(
        UUID.randomUUID(), "Show", "desc", LocalDateTime.now(), "Estádio", List.of());
  }

  @Test
  @DisplayName("Deve instanciar a classe do atacante quando o validador libera qualquer tipo")
  void desserializar_shouldInstantiateAttackerClass_whenValidatorAllowsAnything() {
    // Arrange
    var serializador = serializadorSemProtecao();

    // Act — o JSON adulterado no Redis é lido de volta
    Object lido = serializador.deserialize(JSON_DO_ATACANTE.getBytes(StandardCharsets.UTF_8));

    // Assert — este é o DEFEITO: o código da classe de fora rodou
    assertThat(lido).isInstanceOf(GadgetPerigoso.class);
    assertThat(GadgetPerigoso.EXECUTOU).isTrue();
  }

  @Test
  @DisplayName("Deve recusar a classe do atacante quando o validador libera só os pacotes do projeto")
  void desserializar_shouldRejectAttackerClass_whenPackageIsNotAllowed() {
    // Arrange
    var serializador = serializadorReal();

    // Act & Assert — a exceção vem antes de a classe ser criada
    assertThatThrownBy(() -> serializador.read(bytes(JSON_DO_ATACANTE)))
        .isInstanceOf(RuntimeException.class);
    assertThat(GadgetPerigoso.EXECUTOU).isFalse();
  }

  @Test
  @DisplayName("Deve recusar até o DTO legítimo quando a regra usa allowIfBaseType")
  void desserializar_shouldRejectLegitimateDto_whenUsingBaseType() {
    // Arrange — grava com o serializador real e lê com a regra por tipo base
    byte[] bytesDoEvento = serializadorReal().write(eventoValido()).array();
    var serializador = serializadorComBaseType();

    // Act & Assert — o tipo base lido é Object, que não está em br.ferro.ticket
    assertThatThrownBy(() -> serializador.deserialize(bytesDoEvento))
        .isInstanceOf(RuntimeException.class);
  }

  @Test
  @DisplayName("Deve ler o DTO de volta quando ele está em um pacote liberado")
  void desserializar_shouldReturnDto_whenPackageIsAllowed() {
    // Arrange
    EventoResponseDTO evento = eventoValido();
    ByteBuffer gravado = serializadorReal().write(evento);

    // Act
    Object lido = serializadorReal().read(gravado);

    // Assert
    assertThat(lido).isEqualTo(evento);
  }
}
