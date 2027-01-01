package mmdb

import "testing"

func TestInternCountrySlice(t *testing.T) {
	if got := internLowerCountrySlice("CN"); len(got) != 1 || got[0] != "cn" || cap(got) != 1 {
		t.Fatalf("internLowerCountrySlice(CN) = %#v cap=%d", got, cap(got))
	}
	if got := internExactCountrySlice("jp"); len(got) != 1 || got[0] != "jp" || cap(got) != 1 {
		t.Fatalf("internExactCountrySlice(jp) = %#v cap=%d", got, cap(got))
	}
	if got := internLowerCountrySlice(""); got == nil || len(got) != 0 || cap(got) != 0 {
		t.Fatalf("empty lower = %#v cap=%d", got, cap(got))
	}
	if got := internExactCountrySlice(""); got == nil || len(got) != 0 || cap(got) != 0 {
		t.Fatalf("empty exact = %#v cap=%d", got, cap(got))
	}

	// Capacity is capped at 1 so append can never mutate the shared backing table.
	cn := internLowerCountrySlice("CN")
	extended := append(cn, "extra")
	if len(extended) != 2 || extended[0] != "cn" || extended[1] != "extra" {
		t.Fatalf("extended = %#v", extended)
	}
	if fresh := internLowerCountrySlice("cn"); len(fresh) != 1 || fresh[0] != "cn" {
		t.Fatalf("shared table mutated: %#v", fresh)
	}

	if got := internLowerCountrySlice("USA"); len(got) != 1 || got[0] != "usa" {
		t.Fatalf("3-letter fallback = %#v", got)
	}
	if got := internExactCountrySlice("US"); len(got) != 1 || got[0] != "US" {
		t.Fatalf("exact uppercase fallback = %#v", got)
	}

	if allocs := testing.AllocsPerRun(100, func() {
		if len(internLowerCountrySlice("CN")) != 1 || len(internExactCountrySlice("us")) != 1 || len(internLowerCountrySlice("")) != 0 {
			t.Fatal("unexpected len")
		}
	}); allocs != 0 {
		t.Fatalf("intern country slice allocs = %v, want 0", allocs)
	}
}

func BenchmarkInternCountrySlice(b *testing.B) {
	b.Run("interned", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if len(internLowerCountrySlice("CN")) != 1 {
				b.Fatal("bad")
			}
		}
	})
}
