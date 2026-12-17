# Keystore local

Esta carpeta queda vacía en git. Para firmar releases:

```bash
keytool -genkeypair -v \
  -keystore keystore/lanzar-release.jks \
  -alias lanzar \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Castea, OU=Personal, O=Castea, L=CABA, ST=CABA, C=AR"
```

Y creá `keystore.properties` (ignorado por git):

```properties
storeFile=keystore/lanzar-release.jks
storePassword=...
keyAlias=lanzar
keyPassword=...
```

Guardá una copia del `.jks`: sin él no se puede actualizar la app instalada.
