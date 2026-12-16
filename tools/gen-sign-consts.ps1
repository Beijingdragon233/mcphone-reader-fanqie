# 从 fanqie-desktop 的 appsign.rs 自动生成 Java 常量类，避免手工抄写超长常量表出错
$src = "Y:\mod-手机\fanqie-desktop-src\src-tauri\src\appsign.rs"
$dst = "Y:\mod-手机\mcphone-reader-fanqie\common\src\main\java\com\mcphone\addon\fanqie\data\SignConsts.java"
$text = Get-Content $src -Raw

function Get-HexString([string]$name) {
    $m = [regex]::Match($text, "const\s+$name\s*:\s*&str\s*=\s*`"([0-9a-fA-F]+)`"")
    if (-not $m.Success) { throw "找不到 $name" }
    return $m.Groups[1].Value
}

function Get-Str([string]$name) {
    $m = [regex]::Match($text, "const\s+$name\s*:\s*&str\s*=\s*`"([^`"]+)`"")
    if (-not $m.Success) { throw "找不到 $name" }
    return $m.Groups[1].Value
}

function Get-Numbers([string]$name) {
    $m = [regex]::Match($text, "const\s+$name\s*:\s*\[.*?\]\s*=\s*\[(.*?)\];", 'Singleline')
    if (-not $m.Success) { throw "找不到 $name" }
    $body = $m.Groups[1].Value
    $nums = [regex]::Matches($body, '0x[0-9a-fA-F]+|\d+') | ForEach-Object { $_.Value }
    return $nums
}

function Format-IntArray([string]$name, [string[]]$nums, [int]$perLine = 8) {
    $sb = [System.Text.StringBuilder]::new()
    [void]$sb.AppendLine("    public static final int[] $name = {")
    for ($i = 0; $i -lt $nums.Count; $i += $perLine) {
        $slice = $nums[$i..([Math]::Min($i + $perLine - 1, $nums.Count - 1))]
        [void]$sb.AppendLine("            " + ($slice -join ", ") + ",")
    }
    [void]$sb.AppendLine("    };")
    return $sb.ToString()
}

function Format-IntMatrix([string]$name, [string[]]$nums, [int]$rows, [int]$cols) {
    $sb = [System.Text.StringBuilder]::new()
    [void]$sb.AppendLine("    public static final int[][] $name = {")
    for ($r = 0; $r -lt $rows; $r++) {
        $slice = $nums[($r * $cols)..(($r + 1) * $cols - 1)]
        [void]$sb.AppendLine("            {" + ($slice -join ", ") + "},")
    }
    [void]$sb.AppendLine("    };")
    return $sb.ToString()
}

$sv = Get-Numbers 'BRANCH2_SV'
$iv = Get-Numbers 'BRANCH0_IV'
$tt = Get-Numbers 'BRANCH0_TT'
$init = Get-Numbers 'BRANCH0_INIT'
$rounds = Get-Numbers 'BRANCH0_ROUNDS'
$con2 = Get-Numbers 'AES_CON2'
$order = Get-Numbers 'AES_ORDER'
$initWord = Get-Numbers 'AES_INIT_WORD'

$out = [System.Text.StringBuilder]::new()
[void]$out.AppendLine('package com.mcphone.addon.fanqie.data;')
[void]$out.AppendLine('')
[void]$out.AppendLine('/**')
[void]$out.AppendLine(' * 新版请求签名用到的常量表，由 fanqie-desktop 的 {@code src-tauri/src/appsign.rs} 自动生成。')
[void]$out.AppendLine(' *')
[void]$out.AppendLine(' * <p>请勿手工修改：这些表是逐字节对拍过的，改一个字节签名就失效。</p>')
[void]$out.AppendLine(' */')
[void]$out.AppendLine('final class SignConsts {')
[void]$out.AppendLine('')
[void]$out.AppendLine('    private SignConsts() {}')
[void]$out.AppendLine('')
[void]$out.AppendLine('    static final String MEDUSA_SIGN_KEY_HEX = "' + (Get-HexString 'MEDUSA_SIGN_KEY_HEX') + '";')
[void]$out.AppendLine('    static final String MEDUSA_AES_KEY_HEX = "' + (Get-HexString 'MEDUSA_AES_KEY_HEX') + '";')
[void]$out.AppendLine('    static final String MEDUSA_AES_IV_HEX = "' + (Get-HexString 'MEDUSA_AES_IV_HEX') + '";')
[void]$out.AppendLine('    static final String BRANCH2_ORDERS_HEX = "' + (Get-HexString 'BRANCH2_ORDERS_HEX') + '";')
[void]$out.AppendLine('')
[void]$out.AppendLine('    /** medusa 的自定义 S 盒：base64 编码的 4 × 256 字节。 */')
[void]$out.AppendLine('    static final String MEDUSA_SBOX_B64 =')
[void]$out.AppendLine('            "' + (Get-Str 'MEDUSA_SBOX_B64') + '";')
[void]$out.AppendLine('')
[void]$out.AppendLine('    static final int GORGON_SDK_VERSION = 67503104;')
[void]$out.AppendLine('    static final String APP_ID = "1967";')
[void]$out.AppendLine('    static final String CHANNEL_ID = "1588093228";')
[void]$out.AppendLine('')
[void]$out.Append((Format-IntArray 'BRANCH2_SV' $sv))
[void]$out.AppendLine('')
[void]$out.Append((Format-IntArray 'BRANCH0_IV' $iv))
[void]$out.AppendLine('')
[void]$out.Append((Format-IntArray 'BRANCH0_TT' $tt))
[void]$out.AppendLine('')
[void]$out.Append((Format-IntArray 'BRANCH0_INIT' $init))
[void]$out.AppendLine('')
[void]$out.Append((Format-IntMatrix 'BRANCH0_ROUNDS' $rounds 6 11))
[void]$out.AppendLine('')
[void]$out.Append((Format-IntMatrix 'AES_CON2' $con2 4 4))
[void]$out.AppendLine('')
[void]$out.Append((Format-IntMatrix 'AES_ORDER' $order 4 16))
[void]$out.AppendLine('')
[void]$out.Append((Format-IntArray 'AES_INIT_WORD' $initWord))
[void]$out.AppendLine('}')

Set-Content -Path $dst -Value $out.ToString() -Encoding UTF8
"generated: $dst"
"sv=$($sv.Count) iv=$($iv.Count) tt=$($tt.Count) init=$($init.Count) rounds=$($rounds.Count) con2=$($con2.Count) order=$($order.Count) initWord=$($initWord.Count)"
"sboxLen=$((Get-Str 'MEDUSA_SBOX_B64').Length) ordersLen=$((Get-HexString 'BRANCH2_ORDERS_HEX').Length)"

