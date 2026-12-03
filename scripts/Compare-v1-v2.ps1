[CmdletBinding()]
param(
    [ValidateSet('A', 'B', 'C', 'All')]
    [string]$Scenario = 'All',
    [ValidateSet('v1', 'v2', 'both')]
    [string]$Mode = 'both',
    [ValidateRange(1, 20)]
    [int]$PaymentFailureSamples = 6
)

$ErrorActionPreference = 'Stop'
$repositoryRoot = Split-Path -Parent $PSScriptRoot
$faultScript = Join-Path $PSScriptRoot 'Set-ChaosFault.ps1'

function Invoke-DockerCompose {
    param([string[]]$ComposeArguments)

    & docker compose @ComposeArguments
    if ($LASTEXITCODE -ne 0) {
        throw "docker compose failed (exit code $LASTEXITCODE): $($ComposeArguments -join ' ')"
    }
}

function Wait-ForReadiness {
    param(
        [Parameter(Mandatory = $true)]
        [string]$ServiceName,
        [Parameter(Mandatory = $true)]
        [string]$Url,
        [int]$TimeoutSeconds = 120
    )

    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        try {
            $response = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3 -ErrorAction Stop
            if ([int]$response.StatusCode -eq 200) {
                Write-Host "$ServiceName readiness: PASS"
                return
            }
        } catch {
            Start-Sleep -Seconds 2
        }
    }

    throw "$ServiceName did not become ready within $TimeoutSeconds seconds: $Url"
}

function Set-OrderMode {
    param([ValidateSet('v1', 'v2')][string]$Version)

    $env:RESILIENCE_MODE = if ($Version -eq 'v2') { 'on' } else { 'off' }
    Write-Host "`nStarting Order $Version..."
    Invoke-DockerCompose @('up', '-d', '--no-deps', '--force-recreate', 'order-service')
    Wait-ForReadiness -ServiceName 'Order' -Url 'http://localhost:8080/actuator/health/readiness'
}

function Invoke-DemoRequest {
    param(
        [Parameter(Mandatory = $true)]
        [ValidateSet('GET', 'POST')]
        [string]$Method,
        [Parameter(Mandatory = $true)]
        [string]$Uri,
        [hashtable]$Headers = @{},
        [AllowNull()]
        [string]$Body,
        [int]$TimeoutSeconds = 90
    )

    $request = @{
        Method = $Method
        Uri = $Uri
        Headers = $Headers
        UseBasicParsing = $true
        TimeoutSec = $TimeoutSeconds
        ErrorAction = 'Stop'
    }
    if ($null -ne $Body) {
        $request.ContentType = 'application/json'
        $request.Body = $Body
    }

    $timer = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $response = Invoke-WebRequest @request
        return [pscustomobject]@{
            StatusCode = [int]$response.StatusCode
            Content = $response.Content
            Headers = $response.Headers
            ElapsedMs = $timer.ElapsedMilliseconds
        }
    } catch {
        $errorResponse = $_.Exception.Response
        if ($null -eq $errorResponse) {
            throw
        }

        $content = $_.ErrorDetails.Message
        if ([string]::IsNullOrWhiteSpace($content)) {
            if ($errorResponse.PSObject.Methods.Name -contains 'GetResponseStream') {
                $stream = $errorResponse.GetResponseStream()
                if ($null -ne $stream) {
                    $reader = New-Object System.IO.StreamReader($stream)
                    try {
                        $content = $reader.ReadToEnd()
                    } finally {
                        $reader.Dispose()
                    }
                }
            } elseif ($errorResponse.PSObject.Properties.Name -contains 'Content') {
                $responseContent = $errorResponse.Content
                if ($null -ne $responseContent -and
                    $responseContent.PSObject.Methods.Name -contains 'ReadAsStringAsync') {
                    $content = $responseContent.ReadAsStringAsync().GetAwaiter().GetResult()
                }
            }
        }

        return [pscustomobject]@{
            StatusCode = [int]$errorResponse.StatusCode
            Content = $content
            Headers = $errorResponse.Headers
            ElapsedMs = $timer.ElapsedMilliseconds
        }
    } finally {
        $timer.Stop()
    }
}

function New-TestOrder {
    param(
        [string]$IdempotencyKey,
        [string]$CustomerId,
        [int]$Quantity = 1
    )

    $body = @{
        customerId = $CustomerId
        items = @(@{ sku = 'SKU-001'; quantity = $Quantity })
    } | ConvertTo-Json -Depth 5 -Compress

    Invoke-DemoRequest -Method POST -Uri 'http://localhost:8080/orders' `
        -Headers @{
            'Idempotency-Key' = $IdempotencyKey
            'X-Correlation-Id' = "step6-$([guid]::NewGuid().ToString('N'))"
        } -Body $body
}

function Get-JsonBody {
    param([Parameter(Mandatory = $true)][string]$Content)

    if ([string]::IsNullOrWhiteSpace($Content)) {
        throw 'Expected a JSON response body, but the response body was empty.'
    }
    $Content | ConvertFrom-Json
}

function Get-DatabaseCount {
    param(
        [Parameter(Mandatory = $true)]
        [ValidateSet('orders', 'payments')]
        [string]$Database,
        [Parameter(Mandatory = $true)]
        [string[]]$OrderIds
    )

    foreach ($orderId in $OrderIds) {
        if ($orderId -notmatch '^[A-Fa-f0-9-]{36}$') {
            throw "Refusing to use an unexpected orderId in a SQL query: $orderId"
        }
    }

    $quotedIds = ($OrderIds | ForEach-Object { "'$_'" }) -join ','
    if ($Database -eq 'orders') {
        $sql = "SELECT count(*) FROM orders WHERE id IN ($quotedIds);"
    } else {
        $sql = "SELECT count(*) FROM payments WHERE order_id IN ($quotedIds);"
    }

    $output = & docker compose exec -T postgres psql -U demo -d $Database -Atc $sql
    if ($LASTEXITCODE -ne 0) {
        throw "Could not query the $Database database."
    }
    $result = ("$output" -split "\r?\n" | Where-Object { $_.Trim() } | Select-Object -Last 1).Trim()
    [int]$result
}

function Invoke-ScenarioA {
    $warmup = Invoke-DemoRequest -Method GET -Uri 'http://localhost:8080/products'
    if ($warmup.StatusCode -ne 200) {
        throw "Could not warm the product cache: HTTP $($warmup.StatusCode)"
    }

    $seed = New-TestOrder -IdempotencyKey "step6-A-seed-$([guid]::NewGuid().ToString('N'))" `
        -CustomerId 'step6-A-seed'
    if ($seed.StatusCode -ne 201 -and $seed.StatusCode -ne 202) {
        throw "Could not create the order used to test the read path: HTTP $($seed.StatusCode)"
    }
    $orderId = (Get-JsonBody -Content $seed.Content).orderId

    & $faultScript -Scenario A | Out-Null
    $productsJob = Start-Job -ArgumentList 'http://localhost:8080/products' -ScriptBlock {
        param($Uri)
        $timer = [System.Diagnostics.Stopwatch]::StartNew()
        try {
            $response = Invoke-WebRequest -Uri $Uri -UseBasicParsing -TimeoutSec 30 -ErrorAction Stop
            $json = $response.Content | ConvertFrom-Json
            $staleProperty = $json.PSObject.Properties['stale']
            $stale = if ($null -eq $staleProperty) { $false } else { [bool]$staleProperty.Value }
            "GET /products HTTP=$($response.StatusCode) elapsedMs=$($timer.ElapsedMilliseconds) stale=$stale"
        } catch {
            $status = if ($null -eq $_.Exception.Response) { 'ERR' } else { [int]$_.Exception.Response.StatusCode }
            "GET /products HTTP=$status error=$($_.Exception.Message)"
        } finally {
            $timer.Stop()
        }
    }

    Start-Sleep -Milliseconds 200
    $read = Invoke-DemoRequest -Method GET -Uri "http://localhost:8080/orders/$orderId"
    Write-Host "GET /orders/$orderId HTTP=$($read.StatusCode) elapsedMs=$($read.ElapsedMs)"
    Wait-Job -Job $productsJob | Out-Null
    Receive-Job -Job $productsJob
    Remove-Job -Job $productsJob
}

function Invoke-ScenarioB {
    & $faultScript -Scenario B | Out-Null
    $results = for ($index = 1; $index -le $PaymentFailureSamples; $index++) {
        $response = New-TestOrder -IdempotencyKey "step6-B-$([guid]::NewGuid().ToString('N'))" `
            -CustomerId "step6-B-$index"
        $body = Get-JsonBody -Content $response.Content
        [pscustomobject]@{
            Attempt = $index
            HttpStatus = $response.StatusCode
            OrderStatus = $body.status
            Degraded = $body.degraded
            Reason = $body.reasons -join ','
        }
    }
    $results | Format-Table -AutoSize
}

function Invoke-ScenarioC {
    & $faultScript -Scenario C | Out-Null
    $key = "step6-C-$([guid]::NewGuid().ToString('N'))"
    $payload = @{
        customerId = 'step6-C-replay'
        items = @(@{ sku = 'SKU-001'; quantity = 1 })
    } | ConvertTo-Json -Depth 5 -Compress
    $headers = @{
        'Idempotency-Key' = $key
        'X-Correlation-Id' = "step6-C-$([guid]::NewGuid().ToString('N'))"
    }

    $first = Invoke-DemoRequest -Method POST -Uri 'http://localhost:8080/orders' `
        -Headers $headers -Body $payload
    $second = Invoke-DemoRequest -Method POST -Uri 'http://localhost:8080/orders' `
        -Headers $headers -Body $payload
    $firstBody = Get-JsonBody -Content $first.Content
    $secondBody = Get-JsonBody -Content $second.Content
    $orderIds = @($firstBody.orderId, $secondBody.orderId) | Select-Object -Unique
    $orderCount = Get-DatabaseCount -Database orders -OrderIds $orderIds
    $paymentCount = Get-DatabaseCount -Database payments -OrderIds $orderIds
    $replayed = $second.Headers['Idempotent-Replayed']

    Write-Host "First:  HTTP=$($first.StatusCode) orderId=$($firstBody.orderId) status=$($firstBody.status)"
    Write-Host "Replay: HTTP=$($second.StatusCode) orderId=$($secondBody.orderId) status=$($secondBody.status) replayed=$replayed"
    Write-Host "Database totals for returned orderIds: orders=$orderCount payments=$paymentCount"
}

Push-Location $repositoryRoot
try {
    Invoke-DockerCompose @('up', '-d', 'postgres', 'inventory-service', 'payment-service')
    Wait-ForReadiness -ServiceName 'Inventory' -Url 'http://localhost:8081/actuator/health/readiness'
    Wait-ForReadiness -ServiceName 'Payment' -Url 'http://localhost:8082/actuator/health/readiness'
    & $faultScript -Scenario Reset | Out-Null

    $scenarios = if ($Scenario -eq 'All') { @('A', 'B', 'C') } else { @($Scenario) }
    $modes = if ($Mode -eq 'both') { @('v1', 'v2') } else { @($Mode) }

    foreach ($currentScenario in $scenarios) {
        foreach ($currentMode in $modes) {
            Write-Host "`n========== Scenario $currentScenario / $currentMode =========="
            Set-OrderMode -Version $currentMode
            & $faultScript -Scenario Reset | Out-Null
            try {
                switch ($currentScenario) {
                    'A' { Invoke-ScenarioA }
                    'B' { Invoke-ScenarioB }
                    'C' { Invoke-ScenarioC }
                }
            } finally {
                & $faultScript -Scenario Reset | Out-Null
            }
        }
    }
} finally {
    & $faultScript -Scenario Reset | Out-Null
    Pop-Location
}
