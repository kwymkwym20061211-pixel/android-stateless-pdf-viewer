#!/bin/sh
# 開発環境の初期化。クローン直後に1回実行する(何度実行しても安全)。
# - .githooks/ をgitのフックディレクトリとして有効化する
# - フックとスクリプトに実行権限を付ける
set -eu

cd "$(dirname "$0")"

git config core.hooksPath .githooks

chmod +x dev-init.sh build.sh gradlew .githooks/*

echo "dev-init: 完了 (core.hooksPath=.githooks, 実行権限を付与)"
