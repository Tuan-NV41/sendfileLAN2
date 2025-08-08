
#!/usr/bin/env bash
set -euo pipefail
REPO_URL="${1:-https://github.com/Tuan-NV41/sendfileLAN2.git}"

git init
git branch -M main || true
git add .
git commit -m "Initial scaffold for sendfileLAN2 (AndroidX + CI fixed)"
git remote add origin "$REPO_URL" || git remote set-url origin "$REPO_URL"
git push -u origin main
echo "Pushed. Check GitHub Actions → Android CI for APK artifact."
