// DroidServer ↔ DroidServer Runner protokolü. Bu dosya iki depoda AYNI tutulur
// (droidserver: app/src/main/aidl/..., droidserver-runner: app/src/main/aidl/...).
// Yalnızca yeni yöntem eklenir (sona); var olanlar değişmez, sürüm `protocol` alanıyla bildirilir.
package com.plyg.droidserver.runner;

interface IRunner {
    /**
     * El sıkışma. clientProtocol: DroidServer'ın protokol sürümü. JSON döner:
     * {"protocol":1,"version":"0.1.0","capabilities":["sms"],"sms":{"permission":true,"telephony":true}}
     */
    String hello(int clientProtocol);

    /** SMS gönderir (uzunsa parçalara bölünür). Boş dize: gönderildi; aksi hata iletisi. */
    String sendSms(String to, String text);
}
