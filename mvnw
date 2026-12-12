#!/usr/bin/env bash
# 本机没有全局 Maven，使用随仓库解压的 tools/apache-maven-3.9.9，
# 并把本地仓库放到 ./.m2repo（沙箱内可写）。全局装了 Maven 的话直接用 mvn 即可。
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MVN="${ROOT}/tools/apache-maven-3.9.9/bin/mvn"
if [[ ! -x "${MVN}" ]]; then
  echo "未找到本地 Maven：${MVN}" >&2
  echo "请执行：./scripts/bootstrap.sh" >&2
  exit 1
fi
exec "${MVN}" -Dmaven.repo.local="${ROOT}/.m2repo" "$@"
