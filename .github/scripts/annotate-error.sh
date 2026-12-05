#!/usr/bin/env bash
# Uso: annotate-error.sh "<titolo>" <file di log>
# Pubblica come annotazione di errore la sezione "What went wrong" di Gradle
# (o le ultime righe del log): le annotazioni sono leggibili anche senza accesso ai log.
TITLE="$1"; LOG="$2"
EXCERPT=$(grep -A 25 "What went wrong" "$LOG" | head -n 60)
[ -n "$EXCERPT" ] || EXCERPT=$(tail -n 40 "$LOG")
MSG=$(printf '%s' "$EXCERPT" | tr -d '\r' | sed 's/%/%25/g' | sed ':a;N;$!ba;s/\n/%0A/g')
echo "::error title=${TITLE}::${MSG}"
