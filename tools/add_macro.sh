#!/usr/bin/env bash
# 사용법: tools/add_macro.sh <코드파일|-> [6자리번호] [이름]  (이름은 앱 목록에 보임)
#  - 앱의 '모두 내보내기'로 만든 코드를 파일(또는 표준입력 -)로 주면 macros/<번호>.txt 로 저장한다.
#  - 번호를 생략하면 안 겹치는 6자리 번호를 새로 뽑는다.
#  - 저장 후 git commit/push 하면 앱에서 그 번호로 받을 수 있다.
set -euo pipefail
cd "$(dirname "$0")/.."
src="${1:-}"; [ -n "$src" ] || { echo "사용법: $0 <코드파일|-> [6자리번호]"; exit 1; }
num="${2:-}"
name="${3:-}"
name="${name//[\/ ]/-}"   # 파일명에 쓸 수 없는 문자는 - 로
if [ -z "$num" ]; then
  while :; do
    num=$(printf '%06d' $((RANDOM * 32768 % 900000 + 100000 + RANDOM % 1000)))
    num=${num: -6}
    [ -e "macros/$num.txt" ] || break
  done
fi
[[ "$num" =~ ^[0-9]{6}$ ]] || { echo "번호는 6자리 숫자여야 합니다"; exit 1; }
mkdir -p macros
file="macros/$num${name:+_$name}.txt"
if [ "$src" = "-" ]; then cat > "$file"; else cp "$src" "$file"; fi
echo "저장: $file  → 앱 '가져오기'의 서버 목록에서 고르거나 번호 $num 입력"
