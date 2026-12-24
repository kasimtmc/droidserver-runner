package com.plyg.droidserver.runner;

/**
 * DroidServer ↔ DroidServer Runner protokolü. İki depoda aynı tutulur; yöntemler yalnızca sona eklenir, sürüm
 * hello()'nun döndürdüğü `protocol` alanıyla bildirilir.
 */
interface IRunner {
    /** Runner bilgisi (JSON): protocol, version, capabilities, sms, container. */
    String hello(int clientProtocol);

    /** Boş dize: gönderildi; aksi hata iletisi. */
    String sendSms(String to, String text);

    /**
     * Container işlemleri (protokol 2): op = pull, run, shell, read, write, signal, list, removeImage, removeData.
     * args ve dönüş JSON; hata: {"error": "..."}. owner: çağıranın bağlayıcısı; ölürse başlattığı container'lar durur.
     */
    String container(String op, String args, IBinder owner);
}
