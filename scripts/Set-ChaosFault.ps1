[CmdletBinding()]
param(
    [ValidateSet('A', 'B', 'C', 'Reset')]
    [string]$Scenario = 'Reset',
    [string]$BaseUrl = 'http://localhost'
)

$ErrorActionPreference = 'Stop'

function Set-Fault {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Uri,
        [Parameter(Mandatory = $true)]
        [hashtable]$Configuration
    )

    $body = $Configuration | ConvertTo-Json -Compress
    Invoke-RestMethod -Method Post -Uri $Uri -ContentType 'application/json' -Body $body -TimeoutSec 10
}

$inventoryUri = "${BaseUrl}:8081/admin/faults"
$paymentUri = "${BaseUrl}:8082/admin/faults"
$normalInventory = @{ mode = 'normal'; latencyMs = 0; errorRate = 0 }
$normalPayment = @{ mode = 'normal'; latencyMs = 0; errorRate = 0; afterCommit = $false }

switch ($Scenario) {
    'A' {
        $inventory = Set-Fault -Uri $inventoryUri -Configuration @{
            mode = 'normal'; latencyMs = 3000; errorRate = 0
        }
        $payment = Set-Fault -Uri $paymentUri -Configuration $normalPayment
    }
    'B' {
        $inventory = Set-Fault -Uri $inventoryUri -Configuration $normalInventory
        $payment = Set-Fault -Uri $paymentUri -Configuration @{
            mode = 'error'; latencyMs = 0; errorRate = 1; afterCommit = $false
        }
    }
    'C' {
        $inventory = Set-Fault -Uri $inventoryUri -Configuration $normalInventory
        $payment = Set-Fault -Uri $paymentUri -Configuration @{
            mode = 'error'; latencyMs = 0; errorRate = 1; afterCommit = $true
        }
    }
    'Reset' {
        $inventory = Set-Fault -Uri $inventoryUri -Configuration $normalInventory
        $payment = Set-Fault -Uri $paymentUri -Configuration $normalPayment
    }
}

Write-Host "Scenario $Scenario configured."
Write-Host "Inventory: $($inventory | ConvertTo-Json -Compress)"
Write-Host "Payment:   $($payment | ConvertTo-Json -Compress)"
