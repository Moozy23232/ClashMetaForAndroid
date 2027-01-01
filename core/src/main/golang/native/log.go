package main

//#include "bridge.h"
import "C"

import (
	"time"
	"unsafe"

	"cfa/native/config"
	"cfa/native/logstream"

	"github.com/metacubex/mihomo/log"
)

type message struct {
	Level   string `json:"level"`
	Message string `json:"message"`
	Time    int64  `json:"time"`
}

func init() {
	go func() {
		sub := config.SubscribeLogcat()
		defer log.UnSubscribe(sub)

		for msg := range sub {
			// The observable also sends messages below the configured
			// level. Skip them before allocating a C string or entering logd.
			if !config.MirrorToLogcat(msg) {
				continue
			}
			cPayload := C.CString(msg.Payload)

			switch msg.LogLevel {
			case log.INFO:
				C.log_info(cPayload)
			case log.ERROR:
				C.log_error(cPayload)
			case log.WARNING:
				C.log_warn(cPayload)
			case log.DEBUG:
				C.log_debug(cPayload)
			case log.SILENT:
				C.log_verbose(cPayload)
			}
		}
	}()
}

//export subscribeLogcat
func subscribeLogcat(remote unsafe.Pointer) C.int64_t {
	id := logstream.Start(func(msg log.Event) bool {
		rMsg := &message{
			Level:   msg.LogLevel.String(),
			Message: msg.Payload,
			Time:    time.Now().UnixNano() / 1000 / 1000,
		}
		return C.logcat_received(remote, marshalJson(rMsg)) == 0
	}, func() { C.release_object(remote) })

	log.Infoln("[APP] Logcat level: %s", log.Level().String())
	return C.int64_t(id)
}

//export unsubscribeLogcat
func unsubscribeLogcat(id C.int64_t) {
	logstream.Stop(int64(id))
}
