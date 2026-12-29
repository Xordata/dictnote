#!/bin/bash
# Разово: сгенерировать release-кит (пароль — в keystore.pass, НЕ коммитить в git)
set -e
P=/u/AISess/tinyasr/dictnote-android
PN=U:/AISess/tinyasr/dictnote-android
if [ ! -f $P/keystore.pass ]; then
  python -c "import secrets,string; open(r'U:\AISess\tinyasr\dictnote-android\keystore.pass','w').write(secrets.token_urlsafe(24))"
  echo "keystore.pass создан"
fi
export KS_PW=$(cat $P/keystore.pass)
keytool -genkeypair -keystore $PN/dictnote.keystore -alias dictnote \
  -keyalg RSA -keysize 2048 -validity 10000 -storetype PKCS12 \
  -dname "CN=DictNote, O=xor.world, L=?, ST=?, C=US" \
  -storepass:env KS_PW -keypass:env KS_PW
unset KS_PW
echo "кит: $PN/dictnote.keystore"
