package laboratorio;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Classe de laboratório, de propósito FORA do pacote {@code br.ferro.ticket}. Representa qualquer
 * classe perigosa que um atacante tente fazer o Java criar. O efeito colateral no construtor faz o
 * papel do código malicioso: se o flag acender, a classe foi instanciada.
 */
public class GadgetPerigoso {

  public static final AtomicBoolean EXECUTOU = new AtomicBoolean(false);

  public GadgetPerigoso() {
    EXECUTOU.set(true);
  }
}
