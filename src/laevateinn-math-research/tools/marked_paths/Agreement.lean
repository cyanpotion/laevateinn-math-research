import Paths
import Series
import Sum

namespace Agreement

/-!
Paths.words n fixes total length. B01.words m fixes the number of letters,
and D05.words m k also fixes the number of double steps. Here n = m + k.
All permutations compare actual words, including the empty word.
-/

theorem fib (n : Nat) : Paths.fib n = B01.fib n := by
  suffices Paths.fib n = B01.fib n ∧ Paths.fib (n+1) = B01.fib (n+1) from this.1
  induction n with
  | zero => exact ⟨rfl, rfl⟩
  | succ n ih =>
    refine ⟨ih.2, ?_⟩
    rw [Paths.fib, B01.fib, ih.1, ih.2]

theorem T (n : Nat) : B01.T n = Int.ofNat (Paths.words n).length := by
  rw [Paths.length_words, fib]
  rfl

theorem series (n N : Nat) (h : n ≤ N) :
    B01.partialSum N n = Int.ofNat (Paths.words n).length ∧
    B01.geometric n = Int.ofNat (Paths.words n).length ∧
    B01.sum (n+1) (fun m => B01.count (B01.words m) n) =
      Int.ofNat (Paths.words n).length := by
  rw [B01.stable n N h, B01.geometric_eq_T, B01.word_count, ← T]
  exact ⟨rfl, rfl, rfl⟩

def encode (w : Paths.Word) : B01.Word :=
  w.map (fun b => if b then B01.Step.D else B01.Step.S)

def decode (u : B01.Word) : Paths.Word :=
  u.map (fun | .S => Paths.S | .D => Paths.D)

theorem decode_encode (w : Paths.Word) : decode (encode w) = w := by
  induction w with
  | nil => rfl
  | cons a w ih => cases a <;> exact congrArg (List.cons _) ih

theorem encode_decode (u : B01.Word) : encode (decode u) = u := by
  induction u with
  | nil => rfl
  | cons a u ih => cases a <;> exact congrArg (List.cons _) ih

theorem decode_injective : Function.Injective decode := by
  intro u v h
  exact (encode_decode u).symm.trans ((congrArg encode h).trans (encode_decode v))

theorem span (w : Paths.Word) : B01.span (encode w) = Paths.distance w := by
  induction w with
  | nil => rfl
  | cons a w ih =>
    change _ = Paths.step a + Paths.distance w
    rw [Nat.add_comm, ← ih]
    cases a <;> rfl

theorem distance (w : Paths.Word) : Paths.distance w = w.length + w.count Paths.D := by
  obtain ⟨len, dist⟩ := Paths.counts w
  rw [dist, len, Nat.two_mul, Nat.add_assoc]

/-- Words from B01 with m letters and physical length n, in the Bool alphabet. -/
def byLetters (n m : Nat) : List Paths.Word :=
  ((B01.words m).filter (fun u => B01.span u == n)).map decode

theorem mem_byLetters (w : Paths.Word) (n m : Nat) :
    w ∈ byLetters n m ↔ Paths.distance w = n ∧ w.length = m := by
  unfold byLetters
  rw [Paths.map_mem]
  constructor
  · rintro ⟨u, hu, rfl⟩
    obtain ⟨hm, hn⟩ := List.mem_filter.mp hu
    rw [B01.mem_words] at hm
    rw [← span, encode_decode]
    exact ⟨Nat.eq_of_beq_eq_true hn, by rw [decode, List.length_map, hm]⟩
  · rintro ⟨hn, hm⟩
    refine ⟨encode w, List.mem_filter.mpr ⟨?_, ?_⟩, decode_encode w⟩
    · rw [B01.mem_words, encode, List.length_map, hm]
    · rw [span, hn]
      exact beq_self_eq_true n

theorem nodup_byLetters (n m : Nat) : (byLetters n m).Nodup :=
  Paths.map_unique decode_injective
    (List.Nodup.sublist List.filter_sublist (B01.nodup_words m))

theorem letters_perm (n m : Nat) :
    (byLetters n m).Perm ((Paths.words n).filter (fun w => w.length == m)) := by
  apply (List.perm_ext_iff_of_nodup (nodup_byLetters n m)
    (List.Nodup.sublist List.filter_sublist (Paths.nodup_words n))).mpr
  intro w
  rw [mem_byLetters, List.mem_filter, Paths.mem_words, beq_iff_eq]

theorem power (n m : Nat) :
    B01.power B01.letter m n = Int.ofNat (byLetters n m).length := by
  rw [B01.power_counts, B01.count, List.countP_eq_length_filter, byLetters, List.length_map]

/-- Keep precisely k double steps at total length n. -/
def byDoubles (n k : Nat) : List Paths.Word :=
  (Paths.words n).filter (fun w => w.count Paths.D == k)

theorem mem_byDoubles (w : Paths.Word) (n k : Nat) :
    w ∈ byDoubles n k ↔ Paths.distance w = n ∧ w.count Paths.D = k := by
  rw [byDoubles, List.mem_filter, Paths.mem_words, beq_iff_eq]

theorem nodup_byDoubles (n k : Nat) : (byDoubles n k).Nodup :=
  List.Nodup.sublist List.filter_sublist (Paths.nodup_words n)

/-- Valid for every n and k. If 2k exceeds n both lists are empty. -/
theorem doubles_perm (n k : Nat) : (byDoubles n k).Perm (D05.words (n-k) k) := by
  apply (List.perm_ext_iff_of_nodup
    (nodup_byDoubles n k)
    (D05.nodup_words (n-k) k)).mpr
  intro w
  rw [mem_byDoubles, D05.mem_words, distance]
  have bound : w.count Paths.D ≤ w.length := List.count_le_length
  change w.length + w.count Paths.D = n ∧ w.count Paths.D = k ↔
    w.length = n-k ∧ w.count Paths.D = k
  omega

theorem fixed_perm (s k : Nat) :
    (byDoubles (s + 2*k) k).Perm (D05.words (s+k) k) := by
  have e := doubles_perm (s + 2*k) k
  rw [Nat.two_mul, ← Nat.add_assoc, Nat.add_sub_cancel] at e
  rw [Nat.two_mul, ← Nat.add_assoc]
  exact e

theorem letters_doubles_perm (m k : Nat) :
    (byLetters (m+k) m).Perm (byDoubles (m+k) k) := by
  apply (List.perm_ext_iff_of_nodup (nodup_byLetters (m+k) m)
    (nodup_byDoubles (m+k) k)).mpr
  intro w
  rw [mem_byLetters, mem_byDoubles, distance]
  omega

theorem series_sum_perm (m k : Nat) :
    (byLetters (m+k) m).Perm (D05.words m k) := by
  have e := doubles_perm (m+k) k
  rw [Nat.add_sub_cancel] at e
  exact (letters_doubles_perm m k).trans e

theorem power_binom (m k : Nat) :
    B01.power B01.letter m (m+k) = Int.ofNat (D05.binom m k) := by
  rw [power, (series_sum_perm m k).length_eq, D05.length_words]

/-- A partition indexed by a statistic of the word cannot duplicate a word
    across different blocks. The bound certifies that no block was omitted. -/
private theorem partition (n r : Nat) (blocks : Nat → List Paths.Word)
    (index : Paths.Word → Nat) (unique : ∀ i, (blocks i).Nodup)
    (mem : ∀ w i, w ∈ blocks i ↔ Paths.distance w = n ∧ index w = i)
    (bound : ∀ w, Paths.distance w = n → index w ≤ r) :
    ((List.range (r+1)).flatMap blocks).Perm (Paths.words n) := by
  have hd : ((List.range (r+1)).flatMap blocks).Nodup := by
    apply List.pairwise_flatMap.mpr
    refine ⟨fun i _ => unique i, List.Pairwise.imp ?_ List.nodup_range⟩
    intro i j hij w hw v hv heq
    subst v
    exact hij (((mem w i).mp hw).2.symm.trans ((mem w j).mp hv).2)
  apply (List.perm_ext_iff_of_nodup hd (Paths.nodup_words n)).mpr
  intro w
  rw [Paths.mem_words, List.mem_flatMap]
  constructor
  · rintro ⟨i, _, hi⟩
    exact ((mem w i).mp hi).1
  · intro hn
    exact ⟨index w, List.mem_range.mpr (Nat.lt_succ_iff.mpr (bound w hn)),
           (mem w _).mpr ⟨hn, rfl⟩⟩

/-- All letter counts appearing in B01.word_count, compared word by word. -/
theorem series_perm (n : Nat) :
    ((List.range (n+1)).flatMap (byLetters n)).Perm (Paths.words n) := by
  apply partition n n (byLetters n) List.length (nodup_byLetters n)
    (fun w m => mem_byLetters w n m)
  intro w hw
  rw [← hw, distance]
  exact Nat.le_add_right _ _

/-- All admissible double-step counts, with D05's *letter* count n-k. -/
theorem sum_perm (n : Nat) :
    ((List.range (n/2+1)).flatMap (fun k => D05.words (n-k) k)).Perm (Paths.words n) := by
  apply partition n (n/2) (fun k => D05.words (n-k) k) (fun w => w.count Paths.D)
    (fun k => D05.nodup_words (n-k) k)
  · intro w k
    exact (doubles_perm n k).mem_iff.symm.trans (mem_byDoubles w n k)
  · intro w hw
    exact (Paths.A01 n w hw).2.2.2.2.1

theorem all_perm (n : Nat) :
    ((List.range (n+1)).flatMap (byLetters n)).Perm
      ((List.range (n/2+1)).flatMap (fun k => D05.words (n-k) k)) :=
  (series_perm n).trans (sum_perm n).symm

theorem binom_fib (n : Nat) :
    ((List.range (n/2+1)).map (fun k => D05.binom (n-k) k)).sum = B01.fib (n+1) := by
  have h := (sum_perm n).length_eq
  simp only [List.length_flatMap, D05.length_words, Paths.length_words, fib] at h
  exact h

private theorem perm_sum {xs ys : List Nat} (h : xs.Perm ys) : xs.sum = ys.sum := by
  induction h with
  | nil => rfl
  | cons _ _ ih => rw [List.sum_cons, List.sum_cons, ih]
  | swap => simp only [List.sum_cons, Nat.add_left_comm]
  | trans _ _ h₁ h₂ => exact h₁.trans h₂

/-- Transport the actual uniform inversion mean along the fixed-count permutation. -/
theorem mean (s k : Nat) :
    (((byDoubles (s+2*k) k).map D05.inversions).sum : Rat) /
      (byDoubles (s+2*k) k).length = (s : Rat) * k / 2 := by
  have h := fixed_perm s k
  rw [perm_sum (h.map D05.inversions), h.length_eq]
  exact D05.mean_inversions s k

end Agreement

#print axioms Agreement.fib
#print axioms Agreement.T
#print axioms Agreement.series
#print axioms Agreement.decode_encode
#print axioms Agreement.encode_decode
#print axioms Agreement.decode_injective
#print axioms Agreement.span
#print axioms Agreement.distance
#print axioms Agreement.mem_byLetters
#print axioms Agreement.nodup_byLetters
#print axioms Agreement.letters_perm
#print axioms Agreement.power
#print axioms Agreement.mem_byDoubles
#print axioms Agreement.nodup_byDoubles
#print axioms Agreement.doubles_perm
#print axioms Agreement.fixed_perm
#print axioms Agreement.letters_doubles_perm
#print axioms Agreement.series_sum_perm
#print axioms Agreement.power_binom
#print axioms Agreement.series_perm
#print axioms Agreement.sum_perm
#print axioms Agreement.all_perm
#print axioms Agreement.binom_fib
#print axioms Agreement.mean
