package app

import (
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

var appVersionName string
var platformVersion int

// A published snapshot is immutable. Tunnel lookups may overlap package updates.
var installedAppsUid atomic.Pointer[map[int]string]

func ApplyVersionName(versionName string) {
	appVersionName = versionName
}

func ApplyPlatformVersion(version int) {
	platformVersion = version
}

func VersionName() string {
	return appVersionName
}

func PlatformVersion() int {
	return platformVersion
}

func NotifyInstallAppsChanged(uidList string) {
	uids := make(map[int]string, strings.Count(uidList, ",")+1)
	for uidList != "" {
		var item string
		item, uidList, _ = strings.Cut(uidList, ",")
		number, name, found := strings.Cut(item, ":")
		if !found || strings.Contains(name, ":") {
			continue
		}
		if uid, err := strconv.Atoi(number); err == nil {
			uids[uid] = name
		}
	}

	installedAppsUid.Store(&uids)
}

func QueryAppByUid(uid int) string {
	uids := installedAppsUid.Load()
	if uids == nil {
		return ""
	}
	return (*uids)[uid]
}

func NotifyTimeZoneChanged(name string, offset int) {
	time.Local = time.FixedZone(name, offset)
}
