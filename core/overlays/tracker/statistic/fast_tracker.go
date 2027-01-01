package statistic

import (
	"time"

	"github.com/metacubex/mihomo/common/atomic"
	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
)

func newTrackerInfo(conn C.Connection, metadata *C.Metadata, uploadTotal, downloadTotal int64) *TrackerInfo {
	id := utils.NewUUIDV4()
	return &TrackerInfo{
		UUID:          id,
		id:            id.String(),
		Start:         time.Now(),
		Metadata:      metadata,
		Chain:         conn.Chains(),
		ProviderChain: conn.ProviderChains(),
		Rule:          "",
		UploadTotal:   atomic.NewInt64(uploadTotal),
		DownloadTotal: atomic.NewInt64(downloadTotal),
	}
}
