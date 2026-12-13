foreach ($p in 35756, 45320, 8932) {
    Stop-Process -Id $p -Force -ErrorAction SilentlyContinue
    'killed ' + $p
}
