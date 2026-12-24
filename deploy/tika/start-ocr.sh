#!/bin/bash
# Starts tika-ocr with the Persian model named in .env (TIKA_FAS_MODEL), or does not start it.
#
#   standard    the image's own (Ubuntu's tesseract-ocr-fas); nothing needed on the host
#   <name>      tessdata/<name>/fas.traineddata on the host, e.g. "best" (README.md, "The Persian model")
#
# Why it refuses rather than warns: with an empty or broken fas.traineddata Tika starts, answers 200 and
# reads every Persian page as Latin noise, with no error anywhere (tried 2026-12-24).
set -euo pipefail

model="${TIKA_FAS_MODEL:-standard}"
system="${TESSDATA_SYSTEM:-/usr/share/tesseract-ocr/5/tessdata}"
models=/tika-models
tessdata=/tmp/tessdata
running=/tmp/fas-model.sha256      # what the health check holds the file to

refuse() {
    echo "tika-ocr NOT STARTED: $1" >&2
    exit 1
}

[[ "$model" =~ ^[A-Za-z0-9._-]+$ && "$model" != .* ]] || refuse "TIKA_FAS_MODEL='$model' is not the name of a directory"

if [[ "$model" == standard ]]; then
    file="$system/fas.traineddata"
else
    file="$models/$model/fas.traineddata"
fi
[[ -f "$file" ]] || refuse "TIKA_FAS_MODEL=$model, and there is no tessdata/$model/fas.traineddata on the host"
[[ -r "$file" ]] || refuse "tessdata/$model/fas.traineddata cannot be read by the container's user (chmod 644)"

sum="$(sha256sum "$file" | cut -d' ' -f1)"

# A model published by others is the file they published: models.sha256 names it. One of our own has no line there.
expected="$(awk -v name="$model/fas.traineddata" '$2 == name { print $1 }' /tika-models.sha256)"
[[ -z "$expected" || "$expected" == "$sum" ]] \
    || refuse "tessdata/$model/fas.traineddata is not the published file (its SHA-256 is $sum, not $expected): download it again"

# The image's directory - eng, osd, the output configurations - with this fas in it.
rm -rf "$tessdata"
mkdir "$tessdata"
ln -s "$system"/* "$tessdata"/
ln -sfn "$file" "$tessdata/fas.traineddata"
export TESSDATA_PREFIX="$tessdata"

# Loaded once, alone, on a blank image: with fas+eng Tesseract carries on without a language it cannot load.
printf 'P5 64 64 255\n%4096s' '' > /tmp/blank.pgm
tesseract /tmp/blank.pgm - -l fas --psm 6 > /dev/null 2> /tmp/fas-model.log \
    || refuse "Tesseract cannot load tessdata/$model/fas.traineddata: $(tail -n 1 /tmp/fas-model.log)"

echo "$sum  $file" > "$running"
echo "tika-ocr: Persian model '$model', SHA-256 $sum"

exec java -cp "/opt/tika-server/*:/opt/tika-server/lib/*:/tika-extras/*" \
    org.apache.tika.server.core.TikaServerCli -h 0.0.0.0 "$@"
