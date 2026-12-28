#!/bin/bash
# Run this script locally to generate the signing.keystore file if it doesn't exist.
# You need keytool (part of JDK) installed on your machine.

if [ -f "signing.keystore" ]; then
    echo "signing.keystore already exists. Skipping generation."
    exit 0
fi

echo "Generating signing.keystore..."
keytool -genkey -v -keystore signing.keystore -alias watchnmaps -keyalg RSA -keysize 2048 -validity 10000 -storepass password -keypass password -dname "CN=WatchNMaps, OU=Android, O=SaiRahul, L=Unknown, S=Unknown, C=US"
echo "Generated signing.keystore with password 'password' and alias 'watchnmaps'."
echo "Please commit this file to your repository as requested."
