package main

/*
#include <stdlib.h>
#include <string.h>
*/
import "C"

import (
	"encoding/json"
	"reflect"
	"unsafe"
)

func marshalJson(obj any) *C.char {
	res, err := json.Marshal(obj)
	if err != nil {
		panic(err.Error())
	}

	ptr := C.malloc(C.size_t(len(res) + 1))
	if ptr == nil {
		panic("out of memory")
	}
	if len(res) > 0 {
		C.memcpy(ptr, unsafe.Pointer(&res[0]), C.size_t(len(res)))
	}
	*(*byte)(unsafe.Add(ptr, len(res))) = 0
	return (*C.char)(ptr)
}

func marshalString(obj any) *C.char {
	if obj == nil {
		return nil
	}

	switch o := obj.(type) {
	case error:
		return C.CString(o.Error())
	case string:
		return C.CString(o)
	}

	panic("invalid marshal type " + reflect.TypeOf(obj).Name())
}
